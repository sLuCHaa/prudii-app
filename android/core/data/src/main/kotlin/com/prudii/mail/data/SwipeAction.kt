package com.prudii.mail.data

/** What swiping a mail in the list does. [NOTHING]: that side cannot be swiped. */
enum class SwipeAction { ARCHIVE, DELETE, MARK_READ, NOTHING }

/** The two sides of a swipe, as they are seen on a left-to-right screen: right moves the row towards the end. */
data class SwipeSides(val right: SwipeAction = SwipeAction.ARCHIVE, val left: SwipeAction = SwipeAction.DELETE)
