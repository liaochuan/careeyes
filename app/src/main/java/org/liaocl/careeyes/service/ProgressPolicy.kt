package org.liaocl.careeyes.service

internal const val PROGRESS_UPDATE_INTERVAL_MS = 30_000L
internal const val EINK_PROGRESS_UPDATE_INTERVAL_MS = 120_000L

/** E-ink can tolerate a coarse progress notification; phones keep the original 30 s cadence. */
internal fun progressUpdateIntervalMs(eink: Boolean): Long =
    if (eink) EINK_PROGRESS_UPDATE_INTERVAL_MS else PROGRESS_UPDATE_INTERVAL_MS
