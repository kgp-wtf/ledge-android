package ledge.core

/**
 * The Rust half of Ledge (see core/src/bridge.rs). Every call may block, so
 * use a background thread. Answers are fields separated by "/", which no file
 * name can contain:
 *
 *     ok/...            it worked
 *     stopped/          stop() was called
 *     error/message     the rest is a sentence for the user
 */
object Native {
    init {
        // Tests on a computer give the full path of a library built for it.
        val path = System.getProperty("ledge.core")
        if (path != null) System.load(path) else System.loadLibrary("ledge_core")
    }

    /**
     * The files of a folder, sorted and grouped: ok/ then for each file
     * group/kind/size/modified/name/ where kind is d (folder), f (file) or
     * l (link), modified is in seconds since 1970, and group is empty without
     * grouping. Files of one group follow each other.
     *
     * [sort] 0 name, 1 modified, 2 size, 3 type. Folders come first, except inside date groups.
     * [group] 0 none, 1 date, 2 type, 3 size, 4 name. [firstDay] 0 is Monday, 6 Sunday.
     */
    external fun list(path: String, showHidden: Boolean, sort: Int, descending: Boolean, group: Int, firstDay: Int): String

    /**
     * A long action, one at a time: ok/skipped/name/name/... with the names
     * that were made and how many links were left out.
     *
     * [action] 0 copy into [target], 1 move into [target], 2 delete for good,
     * 3 compress into a ZIP in the folder [target], 4 extract the one ZIP beside itself,
     * 5 extract some: the first of [sources] is the ZIP, the others are paths inside it
     * such as "photos/a.jpg" (folders with all in them), put into the folder [target],
     * 6 move to the trash of the storage whose top folder is [target],
     * 7 restore: [sources] are folders of the trash, as "top/.LedgeTrash/id"; each goes back
     * to where it was (made again if it is gone), under a free name.
     *
     * The trash is top/.LedgeTrash/id/ with a file "info" (the old full path) and a folder
     * "files" that holds the one item. Deleting an id folder with action 2 deletes it for good.
     */
    external fun run(action: Int, sources: Array<String>, target: String): String

    /** Like [list] without groups, for the folder [inside] ("" or "a/b") of a ZIP file. */
    external fun listZip(zip: String, inside: String, showHidden: Boolean, sort: Int, descending: Boolean): String

    /**
     * The trash of a storage, newest first: ok/ then for each item id/kind/size/deleted/name/folder/
     * where deleted is in seconds since 1970, size is of all in it, and folder is where it was,
     * with U+0000 for each "/". A storage without a trash gives ok/.
     */
    external fun listTrash(top: String): String

    /** ok/0/name */
    external fun rename(path: String, name: String): String

    /** ok/0/name */
    external fun newFolder(folder: String, name: String): String

    /** How far run() is, 0 to 1000. */
    external fun progress(): Int

    /** Makes run() stop soon and clean up after itself. */
    external fun stop()
}
