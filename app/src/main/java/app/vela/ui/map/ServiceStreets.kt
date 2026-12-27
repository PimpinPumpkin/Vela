package app.vela.ui.map

import org.maplibre.android.style.expressions.Expression

/**
 * What the service road layers draw (SPEC 6.3). Liberty's own filter takes classes `service` and `track`. The vector tiles class a pedestrian street as
 * `path` / `pedestrian` and a bus street as `busway`, which no street layer draws, and the basemap's dashed path layer is off with every sidewalk: both
 * would be missing altogether, so they are drawn here. A street under construction has a class of its own and stays out.
 */
internal fun serviceStreetsFilter(bridge: Boolean): Expression {
    fun among(field: Expression, vararg values: String) = Expression.match(field, Expression.literal(false), *values.map { Expression.stop(it, true) }.toTypedArray())
    val on = Expression.match(Expression.get("brunnel"), Expression.literal("ground"), Expression.stop("bridge", "bridge"), Expression.stop("tunnel", "tunnel"))
    return Expression.all(
        Expression.eq(on, Expression.literal(if (bridge) "bridge" else "ground")),
        among(Expression.geometryType(), "LineString", "MultiLineString"),
        Expression.any(
            among(Expression.get("class"), "service", "track", "busway", "bus_guideway"),
            Expression.all(among(Expression.get("class"), "path", "pedestrian"), Expression.eq(Expression.get("subclass"), Expression.literal("pedestrian"))),
        ),
    )
}
