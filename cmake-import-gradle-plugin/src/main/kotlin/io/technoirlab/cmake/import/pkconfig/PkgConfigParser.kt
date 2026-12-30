package io.technoirlab.cmake.import.pkconfig

import io.technoirlab.cmake.import.internal.normalizedPathString
import io.technoirlab.cmake.import.pkconfig.PkgConfigValuePart.Template
import io.technoirlab.cmake.import.pkconfig.PkgConfigValuePart.Verbatim
import java.nio.file.Path
import kotlin.io.path.name

internal class PkgConfigParser {
    /**
     * Parses the [content] of a pkg-config file located in [directory], which defines the `pcfiledir` variable.
     *
     * Like `pkg-config --define-prefix`, a file in `<prefix>/lib/pkgconfig` or `<prefix>/share/pkgconfig` gets `<prefix>` as its
     * `prefix` variable, and later variables that start with the original prefix move along with it.
     */
    fun parse(content: String, directory: Path): PkgConfigMetadata? {
        val prefixRelocation = directory.definedPrefix()?.let(::PrefixRelocation)
        val variables = mutableMapOf<String, PkgConfigValuePart>(
            PC_FILE_DIR_VARIABLE to Verbatim(directory.normalizedPathString()),
        )
        val fields = mutableMapOf<String, String>()
        for (line in content.withoutComments().lineSequence().map(String::trim)) {
            if (line.isEmpty()) continue
            if (line.endsWithUnescapedBackslash()) return null

            val variableMatch = VARIABLE.matchEntire(line)
            if (variableMatch != null) {
                val (name, value) = variableMatch.destructured
                val part = prefixRelocation?.relocate(name, value) ?: Template(value)
                if (variables.put(name, part) != null) return null
                continue
            }

            val fieldMatch = FIELD.matchEntire(line) ?: return null
            val (name, value) = fieldMatch.destructured
            if (fields.put(name, value.trimStart()) != null) return null
        }
        return PkgConfigMetadata(variables, fields)
    }

    /**
     * Removes each comment, which starts at a `#` that no backslash escapes, and unescapes each `\#` outside comments.
     *
     * As in pkgconf, an unescaped backslash at the end of a line continues a comment on the next line.
     */
    private fun String.withoutComments(): String = replace(ESCAPE_OR_COMMENT) { match ->
        when {
            match.value == "\\#" -> "#"
            match.value.startsWith('#') -> ""
            else -> match.value
        }
    }

    private fun String.endsWithUnescapedBackslash(): Boolean = takeLastWhile { it == '\\' }.length % 2 == 1

    private fun Path.definedPrefix(): String? {
        if (!name.equals(PKG_CONFIG_DIRECTORY_NAME, ignoreCase = true)) return null
        val prefixSubdirectory = parent ?: return null
        if (PREFIX_SUBDIRECTORY_NAMES.none { prefixSubdirectory.name.equals(it, ignoreCase = true) }) return null
        return prefixSubdirectory.parent?.normalizedPathString()
    }

    /**
     * Redefines the `prefix` variable as [prefix] and makes later variables under the original prefix reference it.
     */
    private class PrefixRelocation(
        private val prefix: String,
    ) {
        private var originalPrefix = ""

        fun relocate(name: String, value: String): PkgConfigValuePart {
            if (name == PREFIX_VARIABLE) {
                originalPrefix = value.trimEnd('/')
                return Verbatim(prefix)
            }
            val subpath = value.removePrefix(originalPrefix).takeIf { it != value }
            return if (subpath != null && (subpath.isEmpty() || subpath.startsWith('/'))) {
                Template("\${$PREFIX_VARIABLE}$subpath")
            } else {
                Template(value)
            }
        }
    }

    private companion object {
        const val PC_FILE_DIR_VARIABLE = "pcfiledir"
        const val PREFIX_VARIABLE = "prefix"
        const val PKG_CONFIG_DIRECTORY_NAME = "pkgconfig"
        val PREFIX_SUBDIRECTORY_NAMES = listOf("lib", "share")
        val VARIABLE = Regex("([A-Za-z_][A-Za-z0-9_]*)[ \\t]*=[ \\t]*(.*)")
        val FIELD = Regex("([A-Za-z][A-Za-z0-9.]*)[ \\t]*:[ \\t]*(.*)")

        // The quantifier is possessive because a greedy one overflows the stack on long comments.
        val ESCAPE_OR_COMMENT = Regex("""\\.|#(?:\\\R|\\.|[^\r\n])*+""")
    }
}
