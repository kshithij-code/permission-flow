package com.example.cmptest

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
