package android.net

import android.os.Parcel
import sun.misc.Unsafe

/** DataSpec checks for a Uri even when the source needs only the range. The Android constructor is a stub. */
internal class TestUri private constructor() : Uri() {
    companion object {
        fun make() = (Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe)
            .allocateInstance(TestUri::class.java) as Uri
    }

    override fun toString() = "test:video"
    override fun getScheme() = "test"
    override fun isRelative() = false
    override fun isHierarchical() = false
    override fun getSchemeSpecificPart() = "video"
    override fun getEncodedSchemeSpecificPart() = "video"
    override fun getHost() = null
    override fun getPort() = -1
    override fun getAuthority() = null
    override fun getEncodedAuthority() = null
    override fun getQuery() = null
    override fun getEncodedQuery() = null
    override fun getPath() = null
    override fun getEncodedPath() = null
    override fun getUserInfo() = null
    override fun getEncodedUserInfo() = null
    override fun getFragment() = null
    override fun getEncodedFragment() = null
    override fun getLastPathSegment() = null
    override fun getPathSegments() = emptyList<String>()
    override fun buildUpon(): Builder = error("Unused")
    override fun writeToParcel(dest: Parcel, flags: Int) = error("Unused")
    override fun describeContents() = 0
}
