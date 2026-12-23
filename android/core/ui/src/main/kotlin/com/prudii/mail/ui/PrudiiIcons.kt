package com.prudii.mail.ui

import androidx.annotation.DrawableRes

/** Phosphor icons as in the mockups. Draw them with `Icon`, which tints them. */
object PrudiiIcons {
    @DrawableRes val Menu = R.drawable.ic_list
    @DrawableRes val Back = R.drawable.ic_arrow_left
    @DrawableRes val Close = R.drawable.ic_x
    @DrawableRes val Refresh = R.drawable.ic_arrows_clockwise
    @DrawableRes val More = R.drawable.ic_dots_three_vertical
    @DrawableRes val Settings = R.drawable.ic_gear_six
    @DrawableRes val Search = R.drawable.ic_magnifying_glass

    @DrawableRes val Inbox = R.drawable.ic_tray
    @DrawableRes val Sent = R.drawable.ic_paper_plane_tilt
    @DrawableRes val Drafts = R.drawable.ic_file_text
    @DrawableRes val Archive = R.drawable.ic_archive
    @DrawableRes val Spam = R.drawable.ic_warning_octagon
    @DrawableRes val Trash = R.drawable.ic_trash
    @DrawableRes val Folder = R.drawable.ic_folder_simple

    @DrawableRes val Star = R.drawable.ic_star
    @DrawableRes val StarFilled = R.drawable.ic_star_fill
    @DrawableRes val Attachment = R.drawable.ic_paperclip
    /** Marking as read and as unread. */
    @DrawableRes val Mail = R.drawable.ic_envelope_simple
    @DrawableRes val Selected = R.drawable.ic_check

    @DrawableRes val AllDone = R.drawable.ic_check_circle
    @DrawableRes val Offline = R.drawable.ic_cloud_slash
    @DrawableRes val Warning = R.drawable.ic_warning_circle
    @DrawableRes val Paused = R.drawable.ic_battery_warning
    @DrawableRes val Download = R.drawable.ic_download_simple
    @DrawableRes val Compose = R.drawable.ic_pencil_simple
    @DrawableRes val CaretDown = R.drawable.ic_caret_down
    @DrawableRes val Image = R.drawable.ic_image
    @DrawableRes val Reply = R.drawable.ic_arrow_bend_up_left
    @DrawableRes val ReplyAll = R.drawable.ic_arrow_bend_double_up_left
    @DrawableRes val Forward = R.drawable.ic_arrow_bend_up_right
}
