package dev.nova.finder.addon

class CountryGate {

    private val mine: String = java.util.Locale.getDefault().country.lowercase()

    /** True when the stream declares countries and ours is not among them. */
    fun country(list: List<String>): Boolean =
        list.isNotEmpty() && mine.isNotBlank() && list.none { it.equals(mine, ignoreCase = true) }
}
