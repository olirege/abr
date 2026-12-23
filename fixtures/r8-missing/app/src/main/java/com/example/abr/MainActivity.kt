package com.example.abr

import android.app.Activity
import com.example.lib.UsesGone

class MainActivity : Activity() {
    fun touch(): Class<*> = UsesGone::class.java
}
