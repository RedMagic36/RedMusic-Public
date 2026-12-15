package com.music.bitchord.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * Icons taken from Opaline's icon set (Apache-2.0, a derivative of Miuix),
 * path data unchanged.
 *
 * Tint is applied by [androidx.compose.material3.Icon]; the lighter parts of
 * the two-tone device glyphs are the same ink at a lower alpha, so they follow
 * whatever tint they are given.
 */
object OpalineIcons {

    private val ink = SolidColor(Color.Black)

    /** A radar sweep: Listen Together, in the output sheet. */
    val SearchDevice: ImageVector by lazy {
        ImageVector.Builder(
            name = "opaline_search_device", defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 1300.8f, viewportHeight = 1300.8f,
        ).apply {
            // Drawn y-up, as the font it was cut from is.
            group(scaleY = -1f, translationY = 1300.8f) {
                addPath(
                    pathData = addPathNodes("M1036.9 289.4 Q1110.9 367.4 1147.9 467.4 Q1184.9 567.4 1181.9 668.4 Q1178.9 769.4 1137.9 851.4 Q1129.9 869.4 1114.9 872.9 Q1099.9 876.4 1087.9 864.4 L1055.9 836.4 Q1041.9 824.4 1040.4 814.4 Q1038.9 804.4 1042.9 790.4 Q1069.9 726.4 1069.9 651.4 Q1069.9 576.4 1041.4 501.9 Q1012.9 427.4 954.9 367.4 Q877.9 286.4 772.4 256.4 Q666.9 226.4 560.9 251.4 Q454.9 276.4 373.9 353.4 Q292.9 430.4 262.4 535.9 Q231.9 641.4 257.4 747.9 Q282.9 854.4 359.9 935.4 Q430.9 1008.4 525.4 1039.9 Q619.9 1071.4 717.9 1056.9 Q815.9 1042.4 896.9 983.4 L678.9 754.4 Q675.9 751.4 672.9 752.4 Q667.9 753.4 655.9 753.4 Q612.9 751.4 583.4 720.9 Q553.9 690.4 554.9 647.4 Q556.9 605.4 587.4 576.9 Q617.9 548.4 660.9 549.4 Q702.9 550.4 731.9 580.9 Q760.9 611.4 759.9 653.4 Q759.9 664.4 757.9 670.4 Q756.9 674.4 758.9 676.4 L1031.9 962.4 Q1043.9 974.4 1043.4 989.4 Q1042.9 1004.4 1032.9 1016.4 L1018.9 1030.4 Q915.9 1128.4 779.9 1160.4 Q643.9 1192.4 509.9 1153.4 Q375.9 1114.4 277.9 1011.4 Q179.9 908.4 147.9 772.9 Q115.9 637.4 154.4 503.4 Q192.9 369.4 296.9 271.4 Q399.9 173.4 535.9 140.9 Q671.9 108.4 805.9 146.9 Q939.9 185.4 1036.9 289.4 Z"),
                    fill = ink,
                )
            }
        }.build()
    }

    /** This phone, in the output sheet. */
    val DevicePhone: ImageVector by lazy {
        ImageVector.Builder(
            name = "opaline_device_phone", defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 24f, viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = addPathNodes("M8.25 4.0 L15.749 4.0 C15.887 4.0 15.999 4.112 15.999 4.25 L15.999 19.748 C15.999 19.886 15.887 19.998 15.749 19.998 L8.25 19.998 C8.112 19.998 8.0 19.886 8.0 19.748 L8.0 4.25 C8.0 4.112 8.112 4.0 8.25 4.0 Z"),
                fill = ink,
                fillAlpha = 0.29f,
            )
            addPath(
                pathData = addPathNodes("M11.996 6.0 C12.41 6.0 12.746 5.664 12.746 5.25 C12.746 4.835 12.41 4.5 11.996 4.5 C11.582 4.5 11.246 4.835 11.246 5.25 C11.246 5.664 11.582 6.0 11.996 6.0 Z"),
                fill = ink,
            )
            addPath(
                pathData = addPathNodes("M7.302 2.0 L16.701 2.0 C17.419 2.0 18.001 2.582 18.001 3.3 L18.001 20.698 C18.001 21.416 17.419 21.998 16.701 21.998 L7.302 21.998 C6.584 21.998 6.002 21.416 6.002 20.698 L6.002 3.3 C6.002 2.582 6.584 2.0 7.302 2.0 Z"),
                stroke = ink,
                strokeLineWidth = 1.4f,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = addPathNodes("M10.0 18.999 L14.0 18.999"),
                stroke = ink,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    /** Earbuds, in the output sheet. */
    val DeviceEarbuds: ImageVector by lazy {
        ImageVector.Builder(
            name = "opaline_device_earbuds", defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 24f, viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = addPathNodes("M8.286 3.664 C8.908 3.441 9.552 3.463 10.129 3.669 C10.131 3.672 10.133 3.675 10.135 3.678 C10.85 3.936 11.46 4.479 11.79 5.191 C12.355 6.409 12.395 7.826 11.7 9.03 C11.099 10.071 10.08 10.718 8.949 10.95 C8.079 11.128 7.174 10.882 6.517 10.321 C6.513 10.321 6.509 10.32 6.505 10.32 C6.161 10.025 5.884 9.646 5.718 9.194 C5.291 8.034 5.357 6.703 6.021 5.553 C6.547 4.64 7.363 3.996 8.286 3.664 Z M2.449 1.848 C4.148 0.15 6.982 0.518 8.922 2.227 C8.567 2.252 8.208 2.325 7.852 2.453 C6.655 2.883 5.592 3.722 4.906 4.91 C4.041 6.409 3.959 8.14 4.51 9.638 C4.514 9.65 4.519 9.661 4.523 9.673 C4.011 9.395 3.528 9.038 3.099 8.609 C1.162 6.672 0.665 3.633 2.449 1.848 Z M10.675 6.082 C10.177 5.795 9.334 6.322 8.792 7.259 C8.25 8.197 8.216 9.19 8.714 9.478 C9.212 9.765 10.054 9.238 10.596 8.301 C11.137 7.364 11.173 6.37 10.675 6.082 Z"),
                fill = ink,
            )
            addPath(
                pathData = addPathNodes("M3.309 10.433 C4.222 11.044 5.274 11.46 6.342 11.6 C6.765 11.828 7.224 11.984 7.693 12.066 L7.693 16.0 C7.693 17.211 6.711 18.192 5.501 18.193 C4.29 18.193 3.309 17.211 3.309 16.0 L3.309 10.433 Z"),
                fill = ink,
                fillAlpha = 0.29f,
            )
            addPath(
                pathData = addPathNodes("M15.579 8.664 C14.957 8.441 14.314 8.463 13.737 8.669 C13.736 8.672 13.733 8.675 13.731 8.678 C13.016 8.936 12.406 9.481 12.076 10.192 C11.512 11.411 11.471 12.827 12.166 14.03 C12.768 15.072 13.786 15.719 14.917 15.95 C15.788 16.128 16.693 15.882 17.351 15.321 C17.354 15.321 17.356 15.32 17.359 15.319 C17.703 15.024 17.981 14.646 18.147 14.193 C18.574 13.033 18.509 11.703 17.845 10.553 C17.318 9.64 16.503 8.996 15.579 8.664 Z M21.416 6.848 C19.717 5.149 16.882 5.517 14.942 7.227 C15.297 7.252 15.657 7.325 16.014 7.453 C17.21 7.883 18.273 8.722 18.959 9.91 C19.824 11.409 19.906 13.14 19.355 14.638 C19.351 14.649 19.346 14.66 19.342 14.672 C19.854 14.394 20.337 14.038 20.767 13.608 C22.703 11.671 23.2 8.633 21.416 6.848 Z M13.19 11.083 C13.689 10.795 14.532 11.322 15.073 12.26 C15.615 13.197 15.649 14.19 15.151 14.477 C14.653 14.765 13.811 14.238 13.269 13.301 C12.728 12.363 12.693 11.371 13.19 11.083 Z"),
                fill = ink,
            )
            addPath(
                pathData = addPathNodes("M20.557 15.435 C19.643 16.045 18.592 16.46 17.524 16.6 C17.101 16.829 16.641 16.985 16.172 17.067 L16.172 21.0 C16.172 22.211 17.154 23.192 18.364 23.193 C19.575 23.193 20.556 22.211 20.557 21.0 L20.557 15.435 Z"),
                fill = ink,
                fillAlpha = 0.29f,
            )
        }.build()
    }

    /** The player's like button, not liked: the heart in outline. */
    val Favorites: ImageVector by lazy {
        ImageVector.Builder(
            name = "opaline_favorites", defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 1326f, viewportHeight = 1326f,
        ).apply {
            // Drawn y-up, as the font it was cut from is.
            group(scaleY = -1f, translationY = 1326f) {
                addPath(
                    pathData = addPathNodes("M686.5 1092.5 L680.5 1087.5 L670.5 1078.5 Q663.5 1071.5 655.5 1078.5 Q653.5 1081.5 641.5 1091.5 Q599.5 1124.5 547.5 1143.5 Q495.5 1162.5 437.5 1162.5 Q348.5 1162.5 273.5 1119.0 Q198.5 1075.5 154.5 1001.0 Q110.5 926.5 110.5 837.5 Q110.5 742.5 158.5 666.5 Q214.5 571.5 340.0 444.5 Q465.5 317.5 596.5 200.5 Q610.5 188.5 622.0 180.0 Q633.5 171.5 643.5 168.5 Q665.5 163.5 684.5 169.5 Q693.5 171.5 705.5 180.5 Q717.5 189.5 731.5 201.5 Q857.5 314.5 978.0 435.5 Q1098.5 556.5 1159.5 652.5 Q1215.5 735.5 1215.5 837.5 Q1215.5 926.5 1171.5 1001.0 Q1127.5 1075.5 1053.0 1119.0 Q978.5 1162.5 889.5 1162.5 Q831.5 1162.5 779.0 1144.0 Q726.5 1125.5 686.5 1092.5 Z M1099.5 837.5 Q1099.5 772.5 1063.5 717.5 Q1017.5 647.5 933.5 558.5 Q849.5 469.5 789.5 412.5 Q703.5 331.5 674.5 307.5 Q667.5 300.5 663.5 300.5 Q659.5 300.5 652.5 307.5 Q611.5 342.5 529.5 421.5 Q317.5 624.5 257.5 727.5 Q239.5 758.5 233.5 783.0 Q227.5 807.5 227.5 837.5 Q227.5 894.5 255.5 942.5 Q283.5 990.5 332.0 1018.5 Q380.5 1046.5 437.5 1046.5 Q481.5 1046.5 521.0 1029.0 Q560.5 1011.5 589.5 980.5 Q603.5 965.5 614.5 955.5 Q625.5 945.5 635.5 941.5 Q663.5 929.5 691.5 941.5 Q700.5 945.5 710.5 954.0 Q720.5 962.5 737.5 980.5 Q765.5 1011.5 805.0 1029.0 Q844.5 1046.5 889.5 1046.5 Q946.5 1046.5 995.0 1018.5 Q1043.5 990.5 1071.5 942.5 Q1099.5 894.5 1099.5 837.5 Z"),
                    fill = ink,
                    pathFillType = PathFillType.EvenOdd,
                )
            }
        }.build()
    }

    /** The player's like button, liked: the same heart, filled. */
    val FavoritesFill: ImageVector by lazy {
        ImageVector.Builder(
            name = "opaline_favorites_fill", defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 1326f, viewportHeight = 1326f,
        ).apply {
            // Drawn y-up, as the font it was cut from is.
            group(scaleY = -1f, translationY = 1326f) {
                addPath(
                    pathData = addPathNodes("M686.5 1092.5 L680.5 1087.5 L670.5 1078.5 Q663.5 1071.5 655.5 1078.5 Q653.5 1081.5 641.5 1091.5 Q599.5 1124.5 547.5 1143.5 Q495.5 1162.5 437.5 1162.5 Q348.5 1162.5 273.5 1119.0 Q198.5 1075.5 154.5 1001.0 Q110.5 926.5 110.5 837.5 Q110.5 742.5 158.5 666.5 Q214.5 571.5 340.0 444.5 Q465.5 317.5 596.5 200.5 Q610.5 188.5 622.0 180.0 Q633.5 171.5 643.5 168.5 Q665.5 163.5 684.5 169.5 Q693.5 171.5 705.5 180.5 Q717.5 189.5 731.5 201.5 Q857.5 314.5 978.0 435.5 Q1098.5 556.5 1159.5 652.5 Q1215.5 735.5 1215.5 837.5 Q1215.5 926.5 1171.5 1001.0 Q1127.5 1075.5 1053.0 1119.0 Q978.5 1162.5 889.5 1162.5 Q831.5 1162.5 779.0 1144.0 Q726.5 1125.5 686.5 1092.5 Z"),
                    fill = ink,
                )
            }
        }.build()
    }

}
