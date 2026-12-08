package antoine.core

import kotlinx.serialization.Serializable

/** A file the app saved. `location` is a path or a content URI: only the storage code looks inside it. */
@Serializable
data class SavedFile(val location: String)
