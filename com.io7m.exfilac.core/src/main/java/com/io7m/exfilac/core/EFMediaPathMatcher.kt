/*
 * Copyright © 2026 Exfilac GPS contributors
 *
 * Permission to use, copy, modify, and/or distribute this software for any
 * purpose with or without fee is hereby granted, provided that the above
 * copyright notice and this permission notice appear in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
 * WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY
 * SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
 * WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
 * ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR
 * IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
 */

package com.io7m.exfilac.core

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object EFMediaPathMatcher {

  private const val EXTERNAL_STORAGE_AUTHORITY =
    "com.android.externalstorage.documents"

  fun matchesTreeUri(
    treeUri: URI,
    relativePath: String
  ): Boolean {
    val authority = treeUri.authority
    if (authority != null && !authority.equals(EXTERNAL_STORAGE_AUTHORITY, ignoreCase = true)) {
      return true
    }

    val rawPath = treeUri.rawPath ?: return true
    val afterTree = rawPath.substringAfter("/tree/", "")
    if (afterTree.isEmpty()) {
      return true
    }

    val encodedDocId = afterTree.substringBefore('/')
    val docId =
      try {
        URLDecoder.decode(encodedDocId, StandardCharsets.UTF_8)
      } catch (_: IllegalArgumentException) {
        return true
      }

    if (!docId.startsWith("primary:", ignoreCase = true)) {
      return true
    }

    val treePrefix = docId.substringAfter(':').trim('/')
    if (treePrefix.isEmpty()) {
      return true
    }

    val normalizedRel = relativePath.trim('/')
    if (normalizedRel.isEmpty()) {
      return false
    }

    val relLower = normalizedRel.lowercase(Locale.ROOT)
    val prefixLower = treePrefix.lowercase(Locale.ROOT)
    return relLower == prefixLower || relLower.startsWith("$prefixLower/")
  }
}
