package com.falcon.ui.theme;

import java.awt.Color;

public class Colors {

    // Core Surfaces (Charcoal / Dark Slate default, updated dynamically by Theme)
    public static Color SIDEBAR = new Color(15, 19, 26);
    public static Color SIDEBAR_HOVER = new Color(25, 31, 42);
    public static Color SIDEBAR_TEXT = new Color(203, 213, 225);
    public static Color SIDEBAR_ACTIVE_TEXT = new Color(241, 245, 249);
    public static Color SIDEBAR_SELECTED_TINT = new Color(59, 130, 246, 36);

    public static Color BACKGROUND = new Color(19, 23, 31);
    public static Color CARD = new Color(27, 33, 44);
    public static Color CARD_HOVER = new Color(34, 41, 54);
    public static Color INPUT_BG = new Color(22, 27, 36);
    public static Color ELEVATED = new Color(32, 39, 52);

    // Typography & Borders
    public static Color TEXT = new Color(241, 245, 249);
    public static Color SUBTEXT = new Color(148, 163, 184);
    public static Color MUTED = new Color(100, 116, 139);
    public static Color BORDER = new Color(45, 55, 72);
    public static Color BORDER_SUBTLE = new Color(36, 44, 58);

    // Brand / Primary Accent (Restrained Blue)
    public static Color PRIMARY = new Color(59, 130, 246);
    public static Color PRIMARY_HOVER = new Color(37, 99, 235);
    public static Color PRIMARY_SOFT = new Color(59, 130, 246, 30);

    // Semantic Status Colors (Synced/Success, Pending/Warning, Error, Local/Neutral)
    public static Color SUCCESS = new Color(16, 185, 129);
    public static Color SUCCESS_BG = new Color(16, 185, 129, 28);
    public static Color SUCCESS_BORDER = new Color(16, 185, 129, 75);

    public static Color WARNING = new Color(245, 158, 11);
    public static Color WARNING_BG = new Color(245, 158, 11, 28);
    public static Color WARNING_BORDER = new Color(245, 158, 11, 75);

    public static Color ERROR = new Color(239, 68, 68);
    public static Color ERROR_BG = new Color(239, 68, 68, 28);
    public static Color ERROR_BORDER = new Color(239, 68, 68, 75);

    public static Color NEUTRAL_BADGE_BG = new Color(51, 65, 85, 90);
    public static Color NEUTRAL_BADGE_BORDER = new Color(71, 85, 105);

    private Colors() {
    }
}
