package com.akm.lasertag

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

fun Modifier.arena() = background(Color(0xFF090D14)).drawBehind {
    val step = 40.dp.toPx()
    var x = 0f
    while (x < size.width + size.height) {
        drawLine(Color(0x22223548), Offset(x, 0f), Offset(x - size.height, size.height), 2f)
        x += step
    }
}

@Composable
fun Outfit(colors: List<String>, modifier: Modifier = Modifier.size(48.dp, 80.dp)) {
    fun color(hex: String?) = if (hex == null) Color(0xFF223548) else Color(android.graphics.Color.parseColor(hex))
    Canvas(modifier) {
        val w = size.width; val h = size.height
        drawCircle(Color(0xFF223548), h * 0.1f, Offset(w / 2, h * 0.12f))
        drawRoundRect(color(colors.firstOrNull()), Offset(w * 0.15f, h * 0.25f), Size(w * 0.7f, h * 0.37f), CornerRadius(w * 0.15f))
        val legs = color(if (colors.size > 2) colors.last() else null)
        drawRect(legs, Offset(w * 0.22f, h * 0.63f), Size(w * 0.25f, h * 0.37f))
        drawRect(legs, Offset(w * 0.53f, h * 0.63f), Size(w * 0.25f, h * 0.37f))
    }
}

@Composable
fun HpBar(hp: Int, modifier: Modifier) = Row(modifier, Arrangement.spacedBy(3.dp)) {
    val color = if (hp <= 2) Color(0xFFFF3355) else if (hp <= 4) Color(0xFFFFB800) else Color(0xFF00E5FF)
    repeat(10) { Spacer(Modifier.size(12.dp, 22.dp).background(if (it < hp) color else Color(0x55223548))) }
}
