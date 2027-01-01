package app.vela.ui.map

import org.maplibre.android.style.expressions.Expression
import kotlin.math.floor

// Each distinct key costs a draw batch. Keep the top ranks exact and quantize the tail.
internal object SymbolSort {
    const val STEP = 0.5

    private const val RANK_EXACT = 10
    private const val RANK_STEP = 10

    fun step(): Double = app.vela.ui.AppTune.value("sortKeyStep", STEP).coerceIn(0.0, 5.0)

    fun key(prominence: Double, step: Double): Double {
        val exact = 10.0 - prominence
        return if (step <= 0.0) exact else floor(exact / step) * step
    }

    private fun bucket(value: Expression, size: Expression) =
        Expression.product(Expression.floor(Expression.division(value, size)), size)

    fun byProminence(step: Double = step()): Expression {
        val exact = Expression.subtract(Expression.literal(10f), Expression.get("prominence"))
        return if (step <= 0.0) exact else bucket(exact, Expression.literal(step.toFloat()))
    }

    fun byRank(step: Double = step()): Expression {
        val rank = Expression.get("rank")
        return if (step <= 0.0) rank
        else Expression.switchCase(
            Expression.lt(Expression.coalesce(rank, Expression.literal(0)), Expression.literal(RANK_EXACT)), rank,
            bucket(rank, Expression.literal(RANK_STEP)),
        )
    }
}
