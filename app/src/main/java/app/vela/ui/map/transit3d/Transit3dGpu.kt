package app.vela.ui.map.transit3d

/** Which GPUs draw the models with a texture: the Adreno 5xx driver hangs the GPU on them and the process dies. */
internal object Transit3dGpu {
    private val ADRENO_5XX = Regex("""^Adreno \(TM\) 5\d\d""")

    fun texturesOn(renderer: String?): Boolean = renderer == null || !ADRENO_5XX.containsMatchIn(renderer)
}
