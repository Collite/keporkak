package kp.cast

import okio.FileSystem
import okio.Path

/** A breach of a form or of a rule across files: the file, relative to the cast folder, the rule's id and what is wrong. */
data class Finding(val path: String, val rule: String, val text: String)

/** One file of the cast as read: where it stands, its kind and its fields. */
class CastFile(val path: String, val kind: String, val id: String?)

/** The cast folder read whole. */
class Cast(val files: List<CastFile>)

class Read(val cast: Cast, val findings: List<Finding>, val unreadable: List<Finding>)

fun readCast(files: FileSystem, folder: Path): Read = TODO()

class Checked(val cast: Cast, val findings: List<Finding>, val unreadable: List<Finding>)

fun checkCast(files: FileSystem, folder: Path): Checked = TODO()
