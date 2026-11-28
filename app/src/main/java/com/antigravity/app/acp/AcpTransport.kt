package com.antigravity.app.acp

import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

interface AcpTransport {
  fun open(): Pair<InputStream, OutputStream>
  fun close()
  val label: String
}

class SocketTransport(private val host: String, private val port: Int) : AcpTransport {
  private var socket: Socket? = null

  override val label: String get() = "tcp://$host:$port"

  override fun open(): Pair<InputStream, OutputStream> {
    val s = Socket()
    s.tcpNoDelay = true
    s.connect(InetSocketAddress(host, port), 5000)
    socket = s
    return s.getInputStream() to s.getOutputStream()
  }

  override fun close() {
    runCatching { socket?.close() }
    socket = null
  }
}
