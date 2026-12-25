package de.fotocarft.engine

/**
 * The curve PhotoCraft draws through [points], sorted by input: a natural cubic spline, level
 * outside the first and last point. Returns the output for each input from 0 to 255.
 */
fun curveOutputs(points: List<CurvePoint>): FloatArray {
    val n = points.size
    val x = DoubleArray(n) { points[it].input.toDouble() }
    val y = DoubleArray(n) { points[it].output.toDouble() }
    // Second derivatives, from the tridiagonal system of the natural spline.
    val m = DoubleArray(n)
    val c = DoubleArray(n)
    val d = DoubleArray(n)
    for (i in 1 until n - 1) {
        val before = x[i] - x[i - 1]
        val after = x[i + 1] - x[i]
        val slope = (y[i + 1] - y[i]) / after - (y[i] - y[i - 1]) / before
        val divisor = (before + after) / 3 - before / 6 * c[i - 1]
        c[i] = after / 6 / divisor
        d[i] = (slope - before / 6 * d[i - 1]) / divisor
    }
    for (i in n - 2 downTo 1) m[i] = d[i] - c[i] * m[i + 1]

    var k = 0
    return FloatArray(256) { input ->
        val at = input.toDouble()
        val value = when {
            at <= x.first() -> y.first()
            at >= x.last() -> y.last()
            else -> {
                while (x[k + 1] < at) k++
                val h = x[k + 1] - x[k]
                val a = (x[k + 1] - at) / h
                val b = (at - x[k]) / h
                a * y[k] + b * y[k + 1] + ((a * a * a - a) * m[k] + (b * b * b - b) * m[k + 1]) * h * h / 6
            }
        }
        value.coerceIn(0.0, 255.0).toFloat()
    }
}
