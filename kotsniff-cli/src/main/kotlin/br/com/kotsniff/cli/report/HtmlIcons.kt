package br.com.kotsniff.cli.report

/** Inline icons, so that the HTML report needs no external file. */
internal object HtmlIcons {
    val SEARCH = icon("<circle cx=\"7\" cy=\"7\" r=\"4.5\"/><path d=\"M10.5 10.5 14 14\"/>")
    val ARROW = icon("<path d=\"m6 3.5 4.5 4.5L6 12.5\"/>")
    val LEFT = icon("<path d=\"M10 3.5 5.5 8l4.5 4.5\"/>")
    val UP = icon("<path d=\"M3.5 10 8 5.5l4.5 4.5\"/>")
    val DOWN = icon("<path d=\"M3.5 6 8 10.5 12.5 6\"/>")
    val COPY = icon("<rect x=\"5.5\" y=\"5.5\" width=\"8\" height=\"8\" rx=\"1.5\"/><path d=\"M10.5 2.5h-7a1 1 0 0 0-1 1v7\"/>")
    val THEME = icon("<circle cx=\"8\" cy=\"8\" r=\"5.5\"/><path d=\"M8 2.5v11a5.5 5.5 0 0 0 0-11z\" fill=\"currentColor\"/>")

    private fun icon(shape: String): String = "<svg viewBox=\"0 0 16 16\" aria-hidden=\"true\">$shape</svg>"
}
