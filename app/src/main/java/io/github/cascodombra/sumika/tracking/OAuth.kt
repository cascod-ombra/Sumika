package io.github.cascodombra.sumika.tracking

import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64

enum class Service(val label: String, val host: String) {
    ANILIST("AniList", "anilist-auth"),
    MAL("MyAnimeList", "mal-auth"),
}

internal const val MAL_ID = "dcc23320510808cbbd7f4053bb6a4d94"

internal fun nonce(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(48).also(SecureRandom()::nextBytes))

internal fun Service.authorization(state: String, verifier: String) = when (this) {
    Service.ANILIST -> "https://anilist.co/api/v2/oauth/authorize?client_id=60859&response_type=token&state=$state"
    Service.MAL -> "https://myanimelist.net/v1/oauth2/authorize?response_type=code&client_id=$MAL_ID" +
        "&code_challenge=$verifier&code_challenge_method=plain&state=$state"
}

internal fun Service.parseCallback(uri: URI, expected: String): Map<String, String> {
    require(uri.scheme == "sumika" && uri.rawAuthority == host && uri.path.isEmpty())
    val payload = if (this == Service.MAL) uri.rawQuery else uri.rawFragment
    val fields = mutableMapOf<String, String>()
    requireNotNull(payload).split('&').forEach {
        val pair = it.split('=', limit = 2).map { part -> URLDecoder.decode(part, "UTF-8") }
        require(pair.size == 2 && fields.put(pair.first(), pair.last()) == null)
    }
    require(expected.isNotEmpty() && fields["state"] == expected && "error" !in fields)
    require(!fields[if (this == Service.MAL) "code" else "access_token"].isNullOrBlank())
    return fields
}
