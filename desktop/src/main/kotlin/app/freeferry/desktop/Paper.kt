package app.freeferry.desktop

import androidx.compose.ui.graphics.vector.PathParser

/** 纸船的四块，画布 24×24。 */
internal object Paper {
    val sailLeft = path("M12.00,4.16Q11.74,4.16 11.43,4.76L7.19,12.28L12.00,14.13Z")
    val sailRight = path("M12.00,4.16Q12.26,4.16 12.57,4.76L16.81,12.28L12.00,14.13Z")
    val hullLeft = path("M12.00,15.39L2.12,11.60Q0.97,11.17 1.54,12.17L4.70,18.43Q5.45,19.93 7.12,19.93L12.00,19.93Z")
    val hullRight = path("M12.00,15.39L21.88,11.60Q23.03,11.17 22.46,12.17L19.30,18.43Q18.55,19.93 16.88,19.93L12.00,19.93Z")
    private fun path(data: String) = PathParser().parsePathString(data).toPath()
}
