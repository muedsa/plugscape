package com.muedsa.plugscape.core

import co.touchlab.kermit.Logger

internal actual fun writeHttpDebugLog(tag: String, message: String) = Logger.d(message, tag = tag)
