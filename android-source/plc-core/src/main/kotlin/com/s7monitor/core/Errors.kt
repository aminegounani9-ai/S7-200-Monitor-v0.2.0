package com.s7monitor.core

import java.io.IOException

/** Which layer failed. The UI reports this so a USB fault is never shown as a PLC fault. */
enum class LinkLayer { USB, ADAPTER, PLC, S7, APP }

/** A communication failure. [layer] names the first layer that did not behave as expected. */
open class LinkException(val layer: LinkLayer, message: String, cause: Throwable? = null) :
    IOException(message, cause)

class LinkTimeoutException(layer: LinkLayer, message: String) : LinkException(layer, message)

/** The PLC answered, and its answer was a refusal. The link itself is healthy. */
class S7ErrorException(val code: Int, message: String) : LinkException(LinkLayer.S7, message)

/** Raised before anything is transmitted when a request is not on the read-only allowlist. */
class ReadOnlyViolationException(message: String) : SecurityException(message)
