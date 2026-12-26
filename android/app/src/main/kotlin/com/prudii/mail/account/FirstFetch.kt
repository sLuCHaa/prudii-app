package com.prudii.mail.account

import com.prudii.mail.data.AccountKind
import com.prudii.mail.data.db.FolderRole

/** Gmail's copies are loaded when the user opens them; every other selectable folder is part of the first fetch. */
internal fun countsForFirstFetch(kind: AccountKind, role: FolderRole): Boolean =
    !(kind == AccountKind.GMAIL && role in setOf(FolderRole.ALL, FolderRole.STARRED, FolderRole.IMPORTANT))
