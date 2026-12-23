package io.github.cascodombra.sumika.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Icons of the app: one set, drawn on a 24 grid with a rounded 1.8 line. The "Solid" ones mark what is active
 * (open tab, favourite) and the playback controls, which have to stand out over the video.
 */
object SumikaIcons {
    val Home: ImageVector by lazy {
        sumikaIcon("Home",
            shape = "M4.5 10.9L12 4.3L19.5 10.9V18A1.8 1.8 0 0 1 17.7 19.8H6.3A1.8 1.8 0 0 1 4.5 18Z",
            lines = "M9.8 19.8V14.6H14.2V19.8",
        )
    }

    val Library: ImageVector by lazy {
        sumikaIcon("Library",
            shape = "M4.7 4.6H6.9A1.1 1.1 0 0 1 8.0 5.7V18.5A1.1 1.1 0 0 1 6.9 19.6H4.7A1.1 1.1 0 0 1 3.6 18.5V5.7A1.1 1.1 0 0 1 4.7 4.6ZM9.1 7.4H11.3A1.1 1.1 0 0 1 12.4 8.5V18.5A1.1 1.1 0 0 1 11.3 19.6H9.1A1.1 1.1 0 0 1 8 18.5V8.5A1.1 1.1 0 0 1 9.1 7.4ZM13.9 7.2L17.2 6.3A.9 .9 0 0 1 18.3 6.9L21 17.4A.9 .9 0 0 1 20.4 18.5L17.3 19.3A.9 .9 0 0 1 16.2 18.7L13.4 8.3A.9 .9 0 0 1 13.9 7.2Z",
        )
    }

    val Settings: ImageVector by lazy {
        sumikaIcon("Settings",
            shape = "M9.06 6.08Q9.71 5.70 9.80 4.81L9.90 3.81Q9.99 2.92 11.28 2.92L12.72 2.92Q14.01 2.92 14.10 3.81L14.20 4.81Q14.29 5.70 14.94 6.08L15.66 6.50Q16.31 6.87 17.12 6.50L18.04 6.09Q18.86 5.72 19.50 6.83L20.23 8.09Q20.87 9.20 20.14 9.73L19.33 10.31Q18.60 10.84 18.60 11.58L18.60 12.42Q18.60 13.16 19.33 13.69L20.14 14.27Q20.87 14.80 20.23 15.91L19.50 17.17Q18.86 18.28 18.04 17.91L17.12 17.50Q16.31 17.13 15.66 17.50L14.94 17.92Q14.29 18.30 14.20 19.19L14.10 20.19Q14.01 21.08 12.72 21.08L11.28 21.08Q9.99 21.08 9.90 20.19L9.80 19.19Q9.71 18.30 9.06 17.92L8.34 17.50Q7.69 17.13 6.88 17.50L5.96 17.91Q5.14 18.28 4.50 17.17L3.77 15.91Q3.13 14.80 3.86 14.27L4.67 13.69Q5.40 13.16 5.40 12.42L5.40 11.58Q5.40 10.84 4.67 10.31L3.86 9.73Q3.13 9.20 3.77 8.09L4.50 6.83Q5.14 5.72 5.96 6.09L6.88 6.50Q7.69 6.87 8.34 6.50Z",
            lines = "M9.1 12A2.9 2.9 0 1 0 14.9 12A2.9 2.9 0 1 0 9.1 12Z",
        )
    }

    val Book: ImageVector by lazy {
        sumikaIcon("Book",
            shape = "M12 6.6C9.4 4.8 6.4 4.5 3.6 5.2V18.3C6.4 17.6 9.4 17.9 12 19.7C14.6 17.9 17.6 17.6 20.4 18.3V5.2C17.6 4.5 14.6 4.8 12 6.6Z",
            lines = "M12 6.6V19.7",
        )
    }

    val Player: ImageVector by lazy {
        sumikaIcon("Player",
            shape = "M5.9 5H18.1A2.4 2.4 0 0 1 20.5 7.4V16.6A2.4 2.4 0 0 1 18.1 19H5.9A2.4 2.4 0 0 1 3.5 16.6V7.4A2.4 2.4 0 0 1 5.9 5Z",
            lines = "M10.4 9.3V14.7L14.8 12Z",
        )
    }

    val Download: ImageVector by lazy {
        sumikaIcon("Download",
            lines = "M12 4V15M7.2 10.6L12 15.4L16.8 10.6M5 19.8H19",
        )
    }

    val Chart: ImageVector by lazy {
        sumikaIcon("Chart",
            shape = "M5.1 12H6.9A1.1 1.1 0 0 1 8 13.1V18.7A1.1 1.1 0 0 1 6.9 19.8H5.1A1.1 1.1 0 0 1 4 18.7V13.1A1.1 1.1 0 0 1 5.1 12ZM11.1 4.4H12.9A1.1 1.1 0 0 1 14 5.5V18.7A1.1 1.1 0 0 1 12.9 19.8H11.1A1.1 1.1 0 0 1 10 18.7V5.5A1.1 1.1 0 0 1 11.1 4.4ZM17.1 8.6H18.9A1.1 1.1 0 0 1 20 9.7V18.7A1.1 1.1 0 0 1 18.9 19.8H17.1A1.1 1.1 0 0 1 16 18.7V9.7A1.1 1.1 0 0 1 17.1 8.6Z",
        )
    }

    val Tracking: ImageVector by lazy {
        sumikaIcon("Tracking",
            lines = "M4 6.6L5.6 8.2L8.4 5.2M4 13L5.6 14.6L8.4 11.6M12 6.8H20M12 13.2H20M4.6 19.4H20",
        )
    }

    val Backup: ImageVector by lazy {
        sumikaIcon("Backup",
            shape = "M7.4 18.5A4.4 4.4 0 0 1 6.9 9.7A5.6 5.6 0 0 1 17.6 10.6A4 4 0 0 1 17 18.5Z",
            lines = "M12 16V11.4M9.8 13.2L12 11L14.2 13.2",
        )
    }

    val Storage: ImageVector by lazy {
        sumikaIcon("Storage",
            shape = "M5.9 4.6H18.1A1.9 1.9 0 0 1 20 6.5V9.1A1.9 1.9 0 0 1 18.1 11.0H5.9A1.9 1.9 0 0 1 4 9.1V6.5A1.9 1.9 0 0 1 5.9 4.6ZM5.9 13H18.1A1.9 1.9 0 0 1 20 14.9V17.5A1.9 1.9 0 0 1 18.1 19.4H5.9A1.9 1.9 0 0 1 4 17.5V14.9A1.9 1.9 0 0 1 5.9 13Z",
            dots = "M7.6 7.8h.01M7.6 16.2h.01",
        )
    }

    val Theme: ImageVector by lazy {
        sumikaIcon("Theme",
            shape = "M12 3.6C8.2 8.2 5.8 11.4 5.8 14.3A6.2 6.2 0 0 0 18.2 14.3C18.2 11.4 15.8 8.2 12 3.6Z",
            lines = "M9 14.6A3 3 0 0 0 12 17.4",
        )
    }

    val Globe: ImageVector by lazy {
        sumikaIcon("Globe",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M3.5 12H20.5M12 3.5C8 8 8 16 12 20.5C16 16 16 8 12 3.5",
        )
    }

    val Puzzle: ImageVector by lazy {
        sumikaIcon("Puzzle",
            shape = "M9.4 6.8V5.7A2.1 2.1 0 0 1 13.6 5.7V6.8H16.4A1.4 1.4 0 0 1 17.8 8.2V10.9H18.6A2.1 2.1 0 0 1 18.6 15.1H17.8V18.4A1.4 1.4 0 0 1 16.4 19.8H6.2A1.4 1.4 0 0 1 4.8 18.4V8.2A1.4 1.4 0 0 1 6.2 6.8Z",
        )
    }

    val Shield: ImageVector by lazy {
        sumikaIcon("Shield",
            shape = "M12 3.6L18.8 6.2V11.4C18.8 15.9 16 18.9 12 20.4C8 18.9 5.2 15.9 5.2 11.4V6.2Z",
            lines = "M9 11.9L11.2 14.1L15.2 9.9",
        )
    }

    val Info: ImageVector by lazy {
        sumikaIcon("Info",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 11.2V16.2",
            dots = "M12 7.9h.01",
        )
    }

    val Cup: ImageVector by lazy {
        sumikaIcon("Cup",
            shape = "M4.2 8.6H16.4V14.6A4.6 4.6 0 0 1 11.8 19.2H8.8A4.6 4.6 0 0 1 4.2 14.6Z",
            lines = "M16.4 10H17.8A2.4 2.4 0 0 1 17.8 14.8H16.4M8.2 3.8V5.4M12.4 3.8V5.4",
        )
    }

    val Incognito: ImageVector by lazy {
        sumikaIcon("Incognito",
            shape = "M3.9 16.6A2.9 2.9 0 1 0 9.7 16.6A2.9 2.9 0 1 0 3.9 16.6ZM14.3 16.6A2.9 2.9 0 1 0 20.1 16.6A2.9 2.9 0 1 0 14.3 16.6ZM6.3 10.6L7.9 5.2A1.2 1.2 0 0 1 9.4 4.4L12 5.2L14.6 4.4A1.2 1.2 0 0 1 16.1 5.2L17.7 10.6Z",
            lines = "M3.2 10.6H20.8M9.7 16.2C11 15 13 15 14.3 16.2",
        )
    }

    val Search: ImageVector by lazy {
        sumikaIcon("Search",
            shape = "M4.2 10.6A6.4 6.4 0 1 0 17.0 10.6A6.4 6.4 0 1 0 4.2 10.6Z",
            lines = "M15.4 15.4L20 20",
        )
    }

    val Filter: ImageVector by lazy {
        sumikaIcon("Filter",
            lines = "M4 7H20M7 12H17M10 17H14",
        )
    }

    val More: ImageVector by lazy {
        sumikaIcon("More",
            dots = "M12 5.6h.01M12 12h.01M12 18.4h.01",
        )
    }

    val Updates: ImageVector by lazy {
        sumikaIcon("Updates",
            shape = "M6.4 16.6V11A5.6 5.6 0 0 1 17.6 11V16.6L19.2 17.4H4.8Z",
            lines = "M10 20.2H14",
        )
    }

    val Calendar: ImageVector by lazy {
        sumikaIcon("Calendar",
            shape = "M6.2 5.2H17.8A2.2 2.2 0 0 1 20 7.4V17.8A2.2 2.2 0 0 1 17.8 20H6.2A2.2 2.2 0 0 1 4 17.8V7.4A2.2 2.2 0 0 1 6.2 5.2Z",
            lines = "M4 10.2H20M8.4 3.2V6.8M15.6 3.2V6.8",
            dots = "M8.4 14.6h.01M12 14.6h.01",
        )
    }

    val History: ImageVector by lazy {
        sumikaIcon("History",
            lines = "M4.4 5.2V9.4H8.6M4.7 9.2A8.2 8.2 0 1 1 3.9 13.4M12 7.8V12.4L15 14.2",
        )
    }

    val Tag: ImageVector by lazy {
        sumikaIcon("Tag",
            shape = "M4.2 5.6A1.4 1.4 0 0 1 5.6 4.2H11.4L19.7 12.5A1.5 1.5 0 0 1 19.7 14.6L14.6 19.7A1.5 1.5 0 0 1 12.5 19.7L4.2 11.4Z",
            dots = "M8.4 8.4h.01",
        )
    }

    val Migrate: ImageVector by lazy {
        sumikaIcon("Migrate",
            lines = "M4 8.4H19M15.4 4.8L19 8.4L15.4 12M20 15.6H5M8.6 12L5 15.6L8.6 19.2",
        )
    }

    val Show: ImageVector by lazy {
        sumikaIcon("Show",
            shape = "M2.8 12C5 8 8.2 6 12 6C15.8 6 19 8 21.2 12C19 16 15.8 18 12 18C8.2 18 5 16 2.8 12Z",
            lines = "M9.4 12A2.6 2.6 0 1 0 14.6 12A2.6 2.6 0 1 0 9.4 12Z",
        )
    }

    val Hide: ImageVector by lazy {
        sumikaIcon("Hide",
            lines = "M5.6 8.4C4.5 9.4 3.6 10.6 2.8 12C5 16 8.2 18 12 18C13.4 18 14.7 17.7 15.9 17.2M9.4 6.3C10.2 6.1 11.1 6 12 6C15.8 6 19 8 21.2 12C20.6 13.1 19.9 14 19.1 14.9M4.4 4.4L19.6 19.6",
        )
    }

    val Add: ImageVector by lazy {
        sumikaIcon("Add",
            lines = "M12 5V19M5 12H19",
        )
    }

    val Folder: ImageVector by lazy {
        sumikaIcon("Folder",
            shape = "M3.6 7A1.8 1.8 0 0 1 5.4 5.2H9.2L11.4 7.8H18.6A1.8 1.8 0 0 1 20.4 9.6V17A1.8 1.8 0 0 1 18.6 18.8H5.4A1.8 1.8 0 0 1 3.6 17Z",
        )
    }

    val Star: ImageVector by lazy {
        sumikaIcon("Star",
            shape = "M12 3.8L14.5 9.1L20.3 9.8L16 13.8L17.1 19.6L12 16.7L6.9 19.6L8 13.8L3.7 9.8L9.5 9.1Z",
        )
    }

    val SaveFilter: ImageVector by lazy {
        sumikaIcon("SaveFilter",
            shape = "M6.4 5.6A1.8 1.8 0 0 1 8.2 3.8H15.8A1.8 1.8 0 0 1 17.6 5.6V20.2L12 16.2L6.4 20.2Z",
            lines = "M12 7.6V12.4M9.6 10H14.4",
        )
    }

    val Repository: ImageVector by lazy {
        sumikaIcon("Repository",
            shape = "M5.4 10.6V18.4A1.4 1.4 0 0 0 6.8 19.8H17.2A1.4 1.4 0 0 0 18.6 18.4V10.6L20 8.6L17.8 4.4H6.2L4 8.6Z",
            lines = "M4 8.8H20M10 19.8V14.4H14V19.8",
        )
    }

    val AppUpdate: ImageVector by lazy {
        sumikaIcon("AppUpdate",
            shape = "M8.6 3.4H15.4A2.4 2.4 0 0 1 17.8 5.8V18.2A2.4 2.4 0 0 1 15.4 20.6H8.6A2.4 2.4 0 0 1 6.2 18.2V5.8A2.4 2.4 0 0 1 8.6 3.4Z",
            lines = "M12 7.4V14M9.4 11.4L12 14L14.6 11.4",
        )
    }

    val Back: ImageVector by lazy {
        sumikaIcon("Back",
            lines = "M14.8 4.8L7.6 12L14.8 19.2",
            mirror = true,
        )
    }

    val Refresh: ImageVector by lazy {
        sumikaIcon("Refresh",
            lines = "M19.4 12.2A7.4 7.4 0 1 1 17 6.6L19.6 9M19.6 4.4V9H15",
        )
    }

    val Heart: ImageVector by lazy {
        sumikaIcon("Heart",
            shape = "M12 20C5.5 15.4 3.5 12.4 3.5 9.2A4.4 4.4 0 0 1 12 7.4A4.4 4.4 0 0 1 20.5 9.2C20.5 12.4 18.5 15.4 12 20Z",
        )
    }

    val Edit: ImageVector by lazy {
        sumikaIcon("Edit",
            shape = "M5 15.4L15.6 4.8A1.7 1.7 0 0 1 18 4.8L19.2 6A1.7 1.7 0 0 1 19.2 8.4L8.6 19L4.2 19.8Z",
            lines = "M13.6 6.8L17.2 10.4",
        )
    }

    val Image: ImageVector by lazy {
        sumikaIcon("Image",
            shape = "M6.2 4.8H17.8A2.4 2.4 0 0 1 20.2 7.2V16.8A2.4 2.4 0 0 1 17.8 19.2H6.2A2.4 2.4 0 0 1 3.8 16.8V7.2A2.4 2.4 0 0 1 6.2 4.8Z",
            lines = "M4 16.6L8.8 11.8L13 16L15.4 13.6L20 18",
            dots = "M15.6 9h.01",
        )
    }

    val ImageOff: ImageVector by lazy {
        sumikaIcon("ImageOff",
            lines = "M6.4 4.8H17.8A2.4 2.4 0 0 1 20.2 7.2V17.4M18 19.2H6.2A2.4 2.4 0 0 1 3.8 16.8V6.4M4 16.6L8.8 11.8L15.8 18.8M3.8 3.8L20.2 20.2",
        )
    }

    val People: ImageVector by lazy {
        sumikaIcon("People",
            shape = "M5.7 8.4A3.3 3.3 0 1 0 12.3 8.4A3.3 3.3 0 1 0 5.7 8.4ZM2.8 19.2A6.2 6.2 0 0 1 15.2 19.2Z",
            lines = "M15.4 5.4A3.2 3.2 0 0 1 15.4 11.4M17.6 14.2A6.2 6.2 0 0 1 21.2 19.2",
        )
    }

    val Done: ImageVector by lazy {
        sumikaIcon("Done",
            lines = "M5 12.6L9.8 17.4L19 7",
        )
    }

    val DoneAll: ImageVector by lazy {
        sumikaIcon("DoneAll",
            lines = "M2.8 12.8L7.2 17.2L16 7.4M12 16.6L12.6 17.2L21.4 7.4",
        )
    }

    val Undo: ImageVector by lazy {
        sumikaIcon("Undo",
            lines = "M8.4 4.8L4.4 8.8L8.4 12.8M4.6 8.8H14.4A5.2 5.2 0 0 1 14.4 19.2H8",
            mirror = true,
        )
    }

    val OpenWeb: ImageVector by lazy {
        sumikaIcon("OpenWeb",
            lines = "M13.6 4.4H19.6V10.4M19.4 4.6L11.4 12.6M9.4 5.4H6.2A1.8 1.8 0 0 0 4.4 7.2V17.8A1.8 1.8 0 0 0 6.2 19.6H16.8A1.8 1.8 0 0 0 18.6 17.8V14.6",
        )
    }

    val Share: ImageVector by lazy {
        sumikaIcon("Share",
            lines = "M12 14.4V3.8M8.2 7.4L12 3.6L15.8 7.4M7.4 10.6H6.4A1.6 1.6 0 0 0 4.8 12.2V18.6A1.6 1.6 0 0 0 6.4 20.2H17.6A1.6 1.6 0 0 0 19.2 18.6V12.2A1.6 1.6 0 0 0 17.6 10.6H16.6",
        )
    }

    val Clock: ImageVector by lazy {
        sumikaIcon("Clock",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 7.4V12.2L15.2 14",
        )
    }

    val Ongoing: ImageVector by lazy {
        sumikaIcon("Ongoing",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            dots = "M8 12h.01M12 12h.01M16 12h.01",
        )
    }

    val Hiatus: ImageVector by lazy {
        sumikaIcon("Hiatus",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M9.9 9V15M14.1 9V15",
        )
    }

    val Cancelled: ImageVector by lazy {
        sumikaIcon("Cancelled",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M6.2 6.2L17.8 17.8",
        )
    }

    val CheckCircle: ImageVector by lazy {
        sumikaIcon("CheckCircle",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M8 12.3L10.9 15.2L16.2 9.4",
        )
    }

    val Sort: ImageVector by lazy {
        sumikaIcon("Sort",
            lines = "M8 19V5M4.6 8.4L8 5L11.4 8.4M16 5V19M12.6 15.6L16 19L19.4 15.6",
        )
    }

    val Volumes: ImageVector by lazy {
        sumikaIcon("Volumes",
            shape = "M12 3.8L20.6 8.4L12 13L3.4 8.4Z",
            lines = "M3.4 12.4L12 17L20.6 12.4M3.4 16.2L12 20.8L20.6 16.2",
        )
    }

    val ListLines: ImageVector by lazy {
        sumikaIcon("ListLines",
            lines = "M9 6.4H20M9 12H20M9 17.6H20",
            dots = "M4.8 6.4h.01M4.8 12h.01M4.8 17.6h.01",
            mirror = true,
        )
    }

    val Delete: ImageVector by lazy {
        sumikaIcon("Delete",
            shape = "M6 7L6.9 18.6A1.8 1.8 0 0 0 8.7 20.3H15.3A1.8 1.8 0 0 0 17.1 18.6L18 7Z",
            lines = "M4.2 7H19.8M9 6.8V5A1.4 1.4 0 0 1 10.4 3.6H13.6A1.4 1.4 0 0 1 15 5V6.8M10.2 11V16M13.8 11V16",
        )
    }

    val Close: ImageVector by lazy {
        sumikaIcon("Close",
            lines = "M6 6L18 18M18 6L6 18",
        )
    }

    val Chevron: ImageVector by lazy {
        sumikaIcon("Chevron",
            lines = "M9.4 5.6L15.8 12L9.4 18.4",
            mirror = true,
        )
    }

    val Up: ImageVector by lazy {
        sumikaIcon("Up",
            lines = "M5.6 15L12 8.6L18.4 15",
        )
    }

    val Down: ImageVector by lazy {
        sumikaIcon("Down",
            lines = "M5.6 9L12 15.4L18.4 9",
        )
    }

    val ArrowUp: ImageVector by lazy {
        sumikaIcon("ArrowUp",
            lines = "M12 19.4V5M6 10.8L12 4.8L18 10.8",
        )
    }

    val ArrowDown: ImageVector by lazy {
        sumikaIcon("ArrowDown",
            lines = "M12 4.6V19M6 13.2L12 19.2L18 13.2",
        )
    }

    val Warning: ImageVector by lazy {
        sumikaIcon("Warning",
            shape = "M10.6 4.8A1.6 1.6 0 0 1 13.4 4.8L20.8 17.6A1.6 1.6 0 0 1 19.4 20H4.6A1.6 1.6 0 0 1 3.2 17.6Z",
            lines = "M12 9.4V13.4",
            dots = "M12 16.6h.01",
        )
    }

    val Error: ImageVector by lazy {
        sumikaIcon("Error",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 7.6V12.8",
            dots = "M12 16.1h.01",
        )
    }

    val Offline: ImageVector by lazy {
        sumikaIcon("Offline",
            lines = "M8.6 7.2A5.6 5.6 0 0 1 17.6 10.6A4 4 0 0 1 20 16.8M16.6 18.5H7.4A4.4 4.4 0 0 1 6.6 9.8M4 4L20 20",
        )
    }

    val Downloaded: ImageVector by lazy {
        sumikaIcon("Downloaded",
            shape = "M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z",
            lines = "M12 7.4V14.8M8.8 11.8L12 15L15.2 11.8",
        )
    }

    val Next: ImageVector by lazy {
        sumikaIcon("Next",
            shape = "M5.4 6.2V17.8A.9 .9 0 0 0 6.8 18.6L15.4 12.8A.9 .9 0 0 0 15.4 11.2L6.8 5.4A.9 .9 0 0 0 5.4 6.2Z",
            lines = "M18.8 5.4V18.6",
        )
    }

    val Previous: ImageVector by lazy {
        sumikaIcon("Previous",
            shape = "M18.6 6.2V17.8A.9 .9 0 0 1 17.2 18.6L8.6 12.8A.9 .9 0 0 1 8.6 11.2L17.2 5.4A.9 .9 0 0 1 18.6 6.2Z",
            lines = "M5.2 5.4V18.6",
        )
    }

    val Back10: ImageVector by lazy {
        sumikaIcon("Back10",
            lines = "M8.70 3.84A8.8 8.8 0 1 1 4.79 6.95M11.6 1.4L8.7 3.84L11.2 6.5M8.4 9.9L9.9 8.7V15.5M11.8 10.35A1.65 1.65 0 0 1 15.1 10.35V13.85A1.65 1.65 0 0 1 11.8 13.85Z",
        )
    }

    val Forward10: ImageVector by lazy {
        sumikaIcon("Forward10",
            lines = "M15.30 3.84A8.8 8.8 0 1 0 19.21 6.95M12.4 1.4L15.3 3.84L12.8 6.5M8.4 9.9L9.9 8.7V15.5M11.8 10.35A1.65 1.65 0 0 1 15.1 10.35V13.85A1.65 1.65 0 0 1 11.8 13.85Z",
        )
    }

    val Lock: ImageVector by lazy {
        sumikaIcon("Lock",
            shape = "M7.2 10.4H16.8A2.2 2.2 0 0 1 19 12.6V18A2.2 2.2 0 0 1 16.8 20.2H7.2A2.2 2.2 0 0 1 5 18V12.6A2.2 2.2 0 0 1 7.2 10.4Z",
            lines = "M8 10.4V7.8A4 4 0 0 1 16 7.8V10.4",
        )
    }

    val Unlock: ImageVector by lazy {
        sumikaIcon("Unlock",
            shape = "M7.2 10.4H16.8A2.2 2.2 0 0 1 19 12.6V18A2.2 2.2 0 0 1 16.8 20.2H7.2A2.2 2.2 0 0 1 5 18V12.6A2.2 2.2 0 0 1 7.2 10.4Z",
            lines = "M8 10.4V7.8A4 4 0 0 1 15.6 6.2",
        )
    }

    val Speed: ImageVector by lazy {
        sumikaIcon("Speed",
            shape = "M5.6 18.6A8.8 8.8 0 1 1 18.4 18.6Z",
            lines = "M12 13.6L15.6 9",
        )
    }

    val Aspect: ImageVector by lazy {
        sumikaIcon("Aspect",
            shape = "M5.9 5H18.1A2.4 2.4 0 0 1 20.5 7.4V16.6A2.4 2.4 0 0 1 18.1 19H5.9A2.4 2.4 0 0 1 3.5 16.6V7.4A2.4 2.4 0 0 1 5.9 5Z",
            lines = "M7 11V8.4H9.6M17 13V15.6H14.4",
        )
    }

    val Moon: ImageVector by lazy {
        sumikaIcon("Moon",
            shape = "M19.8 14.4A8.4 8.4 0 0 1 9.6 4.2A8.4 8.4 0 1 0 19.8 14.4Z",
        )
    }

    val Episodes: ImageVector by lazy {
        sumikaIcon("Episodes",
            shape = "M14.6 13.6V20L20.2 16.8Z",
            lines = "M4 6.4H20M4 11.6H20M4 16.8H10.6",
            mirror = true,
        )
    }

    val Subtitles: ImageVector by lazy {
        sumikaIcon("Subtitles",
            shape = "M5.9 5H18.1A2.4 2.4 0 0 1 20.5 7.4V16.6A2.4 2.4 0 0 1 18.1 19H5.9A2.4 2.4 0 0 1 3.5 16.6V7.4A2.4 2.4 0 0 1 5.9 5Z",
            lines = "M7 11.2H10.4M13.4 11.2H17M7 15H13M16 15H17",
        )
    }

    val Pip: ImageVector by lazy {
        sumikaIcon("Pip",
            shape = "M12.8 12H19.4A1.2 1.2 0 0 1 20.6 13.2V17.8A1.2 1.2 0 0 1 19.4 19H12.8Z",
            lines = "M9.6 19H5.9A2.4 2.4 0 0 1 3.5 16.6V7.4A2.4 2.4 0 0 1 5.9 5H18.1A2.4 2.4 0 0 1 20.5 7.4V8.6",
        )
    }

    /** A television with waves coming in: play there. */
    val Tv: ImageVector by lazy {
        sumikaIcon("Tv",
            lines = "M3.5 8.6V7.4A2.4 2.4 0 0 1 5.9 5H18.1A2.4 2.4 0 0 1 20.5 7.4V16.6A2.4 2.4 0 0 1 18.1 19H14M3.5 18.9H3.6M3.5 15.4A3.6 3.6 0 0 1 7.1 19M3.5 11.9A7.1 7.1 0 0 1 10.6 19",
        )
    }

    val Sliders: ImageVector by lazy {
        sumikaIcon("Sliders",
            shape = "M12.6 7.4A2.4 2.4 0 1 0 17.4 7.4A2.4 2.4 0 1 0 12.6 7.4ZM6.6 16.6A2.4 2.4 0 1 0 11.4 16.6A2.4 2.4 0 1 0 6.6 16.6Z",
            lines = "M4 7.4H12.6M17.4 7.4H20M4 16.6H6.6M11.4 16.6H20",
        )
    }

    val Brightness: ImageVector by lazy {
        sumikaIcon("Brightness",
            shape = "M8.2 12A3.8 3.8 0 1 0 15.8 12A3.8 3.8 0 1 0 8.2 12Z",
            lines = "M12 3.4V5.2M12 18.8V20.6M3.4 12H5.2M18.8 12H20.6M5.9 5.9L7.2 7.2M16.8 16.8L18.1 18.1M5.9 18.1L7.2 16.8M16.8 7.2L18.1 5.9",
        )
    }

    val Volume: ImageVector by lazy {
        sumikaIcon("Volume",
            shape = "M4 9.4H7.2L11.8 5.4V18.6L7.2 14.6H4Z",
            lines = "M15 9A4.2 4.2 0 0 1 15 15M17.6 6.4A7.8 7.8 0 0 1 17.6 17.6",
            mirror = true,
        )
    }

    val HomeSolid: ImageVector by lazy {
        sumikaIcon("HomeSolid",
            shape = "M10.8 3.5A1.9 1.9 0 0 1 13.2 3.5L19.7 9A2 2 0 0 1 20.4 10.5V18A2.7 2.7 0 0 1 17.7 20.7H15.1V14.9A1 1 0 0 0 14.1 13.9H9.9A1 1 0 0 0 8.9 14.9V20.7H6.3A2.7 2.7 0 0 1 3.6 18V10.5A2 2 0 0 1 4.3 9Z",
            solid = true,
            outlined = false,
        )
    }

    val LibrarySolid: ImageVector by lazy {
        sumikaIcon("LibrarySolid",
            shape = "M4.3 4H6.3A1.3 1.3 0 0 1 7.6 5.3V18.7A1.3 1.3 0 0 1 6.3 20H4.3A1.3 1.3 0 0 1 3 18.7V5.3A1.3 1.3 0 0 1 4.3 4ZM10.3 7H12.3A1.3 1.3 0 0 1 13.6 8.3V18.7A1.3 1.3 0 0 1 12.3 20H10.3A1.3 1.3 0 0 1 9 18.7V8.3A1.3 1.3 0 0 1 10.3 7ZM14.9 7.3L17.4 6.6A1.3 1.3 0 0 1 19 7.5L21.6 17.2A1.3 1.3 0 0 1 20.7 18.8L18.2 19.5A1.3 1.3 0 0 1 16.6 18.6L14 8.9A1.3 1.3 0 0 1 14.9 7.3Z",
            solid = true,
            outlined = false,
        )
    }

    val SettingsSolid: ImageVector by lazy {
        sumikaIcon("SettingsSolid",
            shape = "M9.06 6.08Q9.71 5.70 9.80 4.81L9.90 3.81Q9.99 2.92 11.28 2.92L12.72 2.92Q14.01 2.92 14.10 3.81L14.20 4.81Q14.29 5.70 14.94 6.08L15.66 6.50Q16.31 6.87 17.12 6.50L18.04 6.09Q18.86 5.72 19.50 6.83L20.23 8.09Q20.87 9.20 20.14 9.73L19.33 10.31Q18.60 10.84 18.60 11.58L18.60 12.42Q18.60 13.16 19.33 13.69L20.14 14.27Q20.87 14.80 20.23 15.91L19.50 17.17Q18.86 18.28 18.04 17.91L17.12 17.50Q16.31 17.13 15.66 17.50L14.94 17.92Q14.29 18.30 14.20 19.19L14.10 20.19Q14.01 21.08 12.72 21.08L11.28 21.08Q9.99 21.08 9.90 20.19L9.80 19.19Q9.71 18.30 9.06 17.92L8.34 17.50Q7.69 17.13 6.88 17.50L5.96 17.91Q5.14 18.28 4.50 17.17L3.77 15.91Q3.13 14.80 3.86 14.27L4.67 13.69Q5.40 13.16 5.40 12.42L5.40 11.58Q5.40 10.84 4.67 10.31L3.86 9.73Q3.13 9.20 3.77 8.09L4.50 6.83Q5.14 5.72 5.96 6.09L6.88 6.50Q7.69 6.87 8.34 6.50Z",
            hole = "M9.1 12A2.9 2.9 0 1 0 14.9 12A2.9 2.9 0 1 0 9.1 12Z",
            solid = true,
        )
    }

    val Bookmark: ImageVector by lazy {
        sumikaIcon("Bookmark", shape = "M7.2 4H16.8A1.7 1.7 0 0 1 18.5 5.7V20L12 15.6L5.5 20V5.7A1.7 1.7 0 0 1 7.2 4Z")
    }

    val BookmarkSolid: ImageVector by lazy {
        sumikaIcon("BookmarkSolid", shape = "M7.2 4H16.8A1.7 1.7 0 0 1 18.5 5.7V20L12 15.6L5.5 20V5.7A1.7 1.7 0 0 1 7.2 4Z", solid = true)
    }

    val HeartSolid: ImageVector by lazy {
        sumikaIcon("HeartSolid",
            shape = "M12 20C5.5 15.4 3.5 12.4 3.5 9.2A4.4 4.4 0 0 1 12 7.4A4.4 4.4 0 0 1 20.5 9.2C20.5 12.4 18.5 15.4 12 20Z",
            solid = true,
        )
    }

    val StarSolid: ImageVector by lazy {
        sumikaIcon("StarSolid",
            shape = "M12 3.8L14.5 9.1L20.3 9.8L16 13.8L17.1 19.6L12 16.7L6.9 19.6L8 13.8L3.7 9.8L9.5 9.1Z",
            solid = true,
        )
    }

    val Play: ImageVector by lazy {
        sumikaIcon("Play",
            shape = "M7 5.3V18.7A1 1 0 0 0 8.5 19.5L19 12.9A1.05 1.05 0 0 0 19 11.1L8.5 4.5A1 1 0 0 0 7 5.3Z",
            solid = true,
        )
    }

    val Pause: ImageVector by lazy {
        sumikaIcon("Pause",
            shape = "M7.3 4.8H8.7A1.3 1.3 0 0 1 10 6.1V17.9A1.3 1.3 0 0 1 8.7 19.2H7.3A1.3 1.3 0 0 1 6 17.9V6.1A1.3 1.3 0 0 1 7.3 4.8ZM15.3 4.8H16.7A1.3 1.3 0 0 1 18 6.1V17.9A1.3 1.3 0 0 1 16.7 19.2H15.3A1.3 1.3 0 0 1 14 17.9V6.1A1.3 1.3 0 0 1 15.3 4.8Z",
            solid = true,
        )
    }

    val NextSolid: ImageVector by lazy {
        sumikaIcon("NextSolid",
            shape = "M5.4 6.2V17.8A.9 .9 0 0 0 6.8 18.6L15.4 12.8A.9 .9 0 0 0 15.4 11.2L6.8 5.4A.9 .9 0 0 0 5.4 6.2Z",
            lines = "M18.8 5.4V18.6",
            solid = true,
        )
    }

    val PreviousSolid: ImageVector by lazy {
        sumikaIcon("PreviousSolid",
            shape = "M18.6 6.2V17.8A.9 .9 0 0 1 17.2 18.6L8.6 12.8A.9 .9 0 0 1 8.6 11.2L17.2 5.4A.9 .9 0 0 1 18.6 6.2Z",
            lines = "M5.2 5.4V18.6",
            solid = true,
        )
    }

    val FastForward: ImageVector by lazy {
        sumikaIcon("FastForward",
            shape = "M3.6 6.6V17.4L11.4 12ZM12.4 6.6V17.4L20.4 12Z",
            solid = true,
        )
    }

    val Rewind: ImageVector by lazy {
        sumikaIcon("Rewind",
            shape = "M20.4 6.6V17.4L12.6 12ZM11.6 6.6V17.4L3.6 12Z",
            solid = true,
        )
    }
}

private const val STROKE = 1.8f
private const val DOT = 2.7f

/**
 * [shape] is closed and can be filled, [lines] are open strokes, [dots] are drawn thicker. [hole] is cut out of
 * a solid shape. Everything is white: the caller tints it.
 */
private fun sumikaIcon(
    name: String,
    shape: String = "",
    lines: String = "",
    dots: String = "",
    hole: String = "",
    solid: Boolean = false,
    outlined: Boolean = true,
    mirror: Boolean = false,
): ImageVector = ImageVector.Builder("Sumika.$name", 24.dp, 24.dp, 24f, 24f, autoMirror = mirror).apply {
    val white = SolidColor(Color.White)
    fun stroke(path: String, width: Float) = addPath(
        addPathNodes(path), stroke = white, strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    )
    if (solid) {
        addPath(addPathNodes(shape + hole), pathFillType = if (hole.isEmpty()) PathFillType.NonZero else PathFillType.EvenOdd, fill = white)
    }
    if (shape.isNotEmpty() && outlined) stroke(shape, STROKE)
    if (lines.isNotEmpty()) stroke(lines, STROKE)
    if (dots.isNotEmpty()) stroke(dots, DOT)
}.build()
