package com.keke.telecomflow.core

import java.time.Instant

/** 可注入时钟：单测用固定时刻打闸门，真机用系统时钟。 */
interface AppClock {
    fun now(): Instant
}

object SystemAppClock : AppClock {
    override fun now(): Instant = Instant.now()
}
