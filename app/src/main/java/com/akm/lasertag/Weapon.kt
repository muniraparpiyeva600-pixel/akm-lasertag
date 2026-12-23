package com.akm.lasertag

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*

// Vector AKM. Replace this call with the assets/models/akm.glb renderer later.
fun DrawScope.drawWeapon(u: Float, kick: Float, tilt: Float, magIn: Boolean) {
    val c = center
            translate(8 * u * tilt, 25 * u * tilt + 4 * u * kick) {
                rotate(-55f + 20f * tilt, c) {
                    fun part(x: Float, y: Float, w: Float, h: Float, color: Color) =
                        drawRoundRect(color, c + Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(u))
                    val steel = Color(0xFF25282A)
                    val wood = Color(0xFF8B4A22)
                    part(-2f, 16f, 4f, 6f, steel)      // muzzle brake
                    part(-1f, 21f, 2f, 18f, steel)     // barrel
                    part(-1f, 23f, 4f, 2f, steel)      // front sight
                    part(1f, 34f, 3f, 20f, steel)      // gas tube
                    part(-4f, 38f, 8f, 18f, wood)      // handguard
                    for (i in 0..3) part(-4f, 41f + i * 4, 8f, 1f, Color(0xFF5C2E12))
                    part(-5f, 55f, 10f, 30f, steel)    // receiver
                    part(2f, 57f, 2f, 3f, Color.Gray)  // rear sight
                    if (magIn) drawPath(Path().apply {
                        moveTo(c.x - 5 * u, c.y + 59 * u)
                        quadraticTo(c.x - 17 * u, c.y + 58 * u, c.x - 23 * u, c.y + 47 * u)
                        lineTo(c.x - 27 * u, c.y + 53 * u)
                        quadraticTo(c.x - 19 * u, c.y + 70 * u, c.x - 5 * u, c.y + 69 * u)
                        close()
                    }, Color(0xFF3A3D40))
                    part(-13f, 76f, 10f, 6f, wood)     // pistol grip
                    part(-6f, 84f, 12f, 40f, wood)     // stock
                    val skin = Color(0xFFD9A074)
                    drawCircle(skin, 7 * u, c + Offset(-3 * u, 46 * u))
                    drawCircle(skin, 7 * u, c + Offset(-10 * u, 80 * u))
                    if (kick > 0.4f) drawPath(Path().apply {
                        val pts = listOf(0f to 2f, 3f to 11f, 9f to 9f, 3f to 17f, -3f to 17f, -9f to 9f, -3f to 11f)
                        pts.forEachIndexed { i, (x, y) ->
                            if (i == 0) moveTo(c.x + x * u, c.y + y * u) else lineTo(c.x + x * u, c.y + y * u)
                        }
                        close()
                    }, Gold)
                }
            }
}
