package com.antigravity.app.sandbox

import android.content.Context
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object ProxyServer {
  @Volatile private var port = -1
  @Volatile private var acceptor: ServerSocket? = null
  private val conns = AtomicInteger()
  private val live = AtomicInteger()
  private val errTail = StringBuilder()
  private const val MAX_CONNS = 128

  /**
   * Agent "thinking" phases can leave a CONNECT tunnel completely silent (no
   * bytes in either direction) for minutes before the next streamed chunk.
   * Reap a tunnel only after this long with no activity at all. A shared
   * timestamp is used so a quiet upload direction never kills a live
   * download (and vice versa).
   */
  private const val TUNNEL_IDLE_MS = 15 * 60_000L

  fun ensureStarted(@Suppress("UNUSED_PARAMETER") context: Context): Int {
    if (port > 0 && acceptor?.isClosed == false) return port
    synchronized(this) {
      if (port > 0 && acceptor?.isClosed == false) return port
      try {
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        ss.reuseAddress = true
        acceptor = ss
        port = ss.localPort
        Thread({ acceptLoop(ss) }, "antigravity-proxy-accept").apply {
          isDaemon = true
          start()
        }
        return port
      } catch (e: Exception) {
        note("proxy start failed: $e")
        port = -1
        return -1
      }
    }
  }

  fun port(): Int = port
  fun connections(): Int = conns.get()
  fun liveConnections(): Int = live.get()

  fun errors(): String = synchronized(errTail) { errTail.toString() }

  private fun note(s: String) {
    synchronized(errTail) {
      if (errTail.length > 4000) errTail.delete(0, 2000)
      errTail.append(s).append('\n')
    }
  }

  private fun acceptLoop(ss: ServerSocket) {
    while (true) {
      try {
        val client = ss.accept()
        if (live.get() >= MAX_CONNS) {
          note("conn cap $MAX_CONNS hit")
          try { client.close() } catch (_: Exception) {}
          continue
        }
        Thread({
          try { handle(client) } finally { live.decrementAndGet() }
        }, "antigravity-proxy").apply {
          isDaemon = true
          live.incrementAndGet()
          start()
        }
      } catch (e: Exception) {
        if (ss.isClosed) return
        note("accept: $e")
        try { Thread.sleep(200) } catch (_: InterruptedException) { return }
      }
    }
  }

  private fun handle(client: Socket) {
    try {
      client.tcpNoDelay = true
      client.soTimeout = 30_000
      val input = client.getInputStream()
      val reqline = readLine(input)
      if (reqline.isNullOrEmpty()) {
        client.close()
        return
      }
      val headers = StringBuilder()
      var line: String?
      while (true) {
        line = readLine(input)
        if (line == null || line.isEmpty()) break
        headers.append(line).append("\r\n")
      }
      client.soTimeout = 0
      if (reqline.regionMatches(0, "CONNECT ", 0, 8, ignoreCase = true)) {
        val target = reqline.substring(8).trim().substringBefore(' ')
        doConnect(client, input, target)
      } else {
        doPlainHttp(client, input, reqline, headers.toString())
      }
    } catch (e: Exception) {
      note("client: $e")
      try { client.close() } catch (_: Exception) {}
    }
  }

  private fun doConnect(client: Socket, cin: InputStream, hostport: String) {
    conns.incrementAndGet()
    var host = hostport
    var p = 443
    val c = host.lastIndexOf(':')
    if (c > 0) {
      host = hostport.substring(0, c)
      p = hostport.substring(c + 1).toIntOrNull() ?: 443
    }
    var up: Socket? = null
    try {
      val addrs = InetAddress.getAllByName(host)
      var last: IOException? = null
      for (a in addrs) {
        try {
          up = Socket()
          up.connect(InetSocketAddress(a, p), 15_000)
          break
        } catch (e: IOException) {
          last = e
          try { up?.close() } catch (_: Exception) {}
          up = null
        }
      }
      if (up == null) throw last ?: IOException("no addresses")
      up.tcpNoDelay = true
      val cout = client.getOutputStream()
      cout.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.UTF_8))
      cout.flush()
      pump(client, cin, up)
    } catch (e: Exception) {
      note("CONNECT $hostport failed: $e")
      try {
        val cout = client.getOutputStream()
        cout.write("HTTP/1.1 502 ${sanitize(e)}\r\n\r\n".toByteArray(Charsets.UTF_8))
        cout.flush()
      } catch (_: Exception) {}
      try { client.close() } catch (_: Exception) {}
      try { up?.close() } catch (_: Exception) {}
    }
  }

  private fun doPlainHttp(client: Socket, cin: InputStream, reqline: String, headers: String) {
    conns.incrementAndGet()
    var up: Socket? = null
    try {
      val parts = reqline.split(" ")
      if (parts.size < 2) throw IOException("bad request line")
      val u = URI.create(parts[1])
      val host = u.host ?: throw IOException("no host in ${parts[1]}")
      val p = if (u.port > 0) u.port else 80
      up = Socket()
      up.connect(InetSocketAddress(InetAddress.getByName(host), p), 15_000)
      val uo = up.getOutputStream()
      val pathq = (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
      uo.write("${parts[0]} $pathq HTTP/1.1\r\n".toByteArray(Charsets.UTF_8))
      uo.write("Host: $host${if (p != 80) ":$p" else ""}\r\n".toByteArray(Charsets.UTF_8))
      uo.write("Connection: close\r\n".toByteArray(Charsets.UTF_8))
      uo.write(headers.toByteArray(Charsets.UTF_8))
      uo.write("\r\n".toByteArray(Charsets.UTF_8))
      uo.flush()
      pump(client, cin, up)
    } catch (e: Exception) {
      note("HTTP $reqline failed: $e")
      try { client.close() } catch (_: Exception) {}
    } finally {
      try { up?.close() } catch (_: Exception) {}
    }
  }

  private fun pump(client: Socket, cin: InputStream, up: Socket) {
    try {
      up.getInputStream()
    } catch (e: IOException) {
      try { client.close() } catch (_: Exception) {}
      return
    }
    try { client.keepAlive = true } catch (_: Exception) {}
    try { up.keepAlive = true } catch (_: Exception) {}
    // One timestamp shared by both directions: a tunnel is idle only when
    // NEITHER direction has moved bytes. Per-direction socket timeouts used
    // to kill a streaming response whenever the request side went quiet for
    // 60 s, which made long model thinking look like a network failure.
    val lastActivity = AtomicLong(System.currentTimeMillis())
    val closed = AtomicBoolean(false)
    fun closeAll() {
      if (closed.compareAndSet(false, true)) {
        try { client.close() } catch (_: Exception) {}
        try { up.close() } catch (_: Exception) {}
      }
    }
    val c2u = Thread({
      try { copy(cin, up, lastActivity) } catch (_: Exception) {} finally { closeAll() }
    }, "antigravity-proxy-c2u").apply {
      isDaemon = true
      start()
    }
    val idle = Thread({
      try {
        while (!closed.get()) {
          Thread.sleep(1_000)
          if (System.currentTimeMillis() - lastActivity.get() > TUNNEL_IDLE_MS) {
            note("tunnel idle 15m, closing half-open slot")
            closeAll()
          }
        }
      } catch (_: InterruptedException) {
      }
    }, "antigravity-proxy-idle").apply {
      isDaemon = true
      start()
    }
    try {
      copy(up.getInputStream(), client, lastActivity)
    } catch (_: Exception) {
    } finally {
      closeAll()
      c2u.interrupt()
      idle.interrupt()
    }
  }

  private fun copy(input: InputStream, out: Socket, lastActivity: AtomicLong) {
    val buf = ByteArray(16 * 1024)
    try {
      out.getOutputStream().use { o ->
        var n: Int
        while (input.read(buf).also { n = it } > 0) {
          lastActivity.set(System.currentTimeMillis())
          o.write(buf, 0, n)
        }
        o.flush()
      }
    } catch (_: Exception) {
    } finally {
      try { out.shutdownOutput() } catch (_: Exception) {}
    }
  }

  private fun readLine(input: InputStream): String? {
    val b = StringBuilder(80)
    var prev = -1
    while (true) {
      val i = input.read()
      if (i < 0) return if (b.isEmpty()) null else b.toString()
      if (prev == '\r'.code && i == '\n'.code) return b.substring(0, b.length - 1)
      b.append(i.toChar())
      prev = i
      if (b.length > 8192) throw IOException("header line too long")
    }
  }

  private fun sanitize(t: Throwable): String {
    var m = t.message ?: ""
    m = m.replace("\r", " ").replace("\n", " ")
    return if (m.length > 120) m.substring(0, 120) else m
  }
}
