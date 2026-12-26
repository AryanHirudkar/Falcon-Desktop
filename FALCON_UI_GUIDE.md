# Falcon UI Guide

> This document is the permanent UI reference for Falcon.  
> Every screen must follow these design guidelines.  
> Never redesign any screen unless explicitly instructed.

---

## 1. Design Philosophy

Falcon follows a modern desktop application design.

The UI should feel:

- Minimal
- Clean
- Professional
- Spacious
- Premium
- Easy to navigate

The interface should never look like a traditional Java Swing application.

---

## 2. General Design Rules

- Light theme only.
- White is the primary background.
- Use blue as the primary accent color.
- Rounded corners on cards and buttons.
- Plenty of whitespace.
- Consistent spacing throughout the application.
- Avoid visual clutter.
- No unnecessary borders.
- No gradients unless already present in the finalized design.

All color, font, and spacing values are defined in `com.falcon.ui.theme` (`Colors`, `Fonts`, `Dimensions`). Always use those constants — never hardcode values in UI classes.

---

## 3. Color Palette

| Role | Value | Theme Constant |
|------|-------|----------------|
| **Primary Blue** | `#2563EB` (RGB 37, 99, 235) | `Colors.PRIMARY` |
| **Background** | White | `Colors.BACKGROUND` |
| **Card Background** | Very Light Gray `#FAFAFA` | `Colors.CARD` |
| **Primary Text** | Dark Gray `#111827` | `Colors.TEXT` |
| **Secondary Text** | Medium Gray `#6B7280` | `Colors.SUBTEXT` |
| **Border** | Light Gray `#E5E7EB` | `Colors.BORDER` |
| **Sidebar** | Dark Blue `#0A1830` | `Colors.SIDEBAR` |
| **Danger** | Red | Use consistently for destructive actions |
| **Success** | Green | Use consistently for positive feedback |

---

## 4. Typography

Font family: **Segoe UI** (defined in `Fonts`).

| Role | Style | Theme Constant |
|------|-------|----------------|
| **Application Name** — *Falcon* | Large, Bold (36px) | `Fonts.TITLE` |
| **Main Heading** | Large, Bold (26px) | `Fonts.HEADING` |
| **Subheading** | Medium, Regular (16px) | `Fonts.BODY` |
| **Body** | Normal (16px) | `Fonts.BODY` |
| **Caption** | Small (13px) | `Fonts.SMALL` |

---

## 5. Buttons

### Primary Button

- Filled
- Rounded (`Dimensions.BUTTON_RADIUS`)
- Blue background (`Colors.PRIMARY`)
- White text
- Height: `Dimensions.BUTTON_HEIGHT`

### Secondary Button

- White background
- Blue border (`Colors.PRIMARY`)
- Blue text
- Rounded

### Hover

- Slight darkening only.
- No animation.

Use `FalconButton` from `com.falcon.components.buttons` for all buttons.

---

## 6. Cards

Cards should have:

- Rounded corners (`Dimensions.CARD_RADIUS`)
- Soft shadow
- White or card background (`Colors.CARD`)
- Comfortable padding (`Dimensions.PADDING`)

Use `FalconPanel` from `com.falcon.components.containers` as the base card component.

---

## 7. Sidebar

The sidebar design is **FINAL**. Never redesign it.

**Rules:**

- Fixed width (`Dimensions.SIDEBAR_WIDTH`)
- Dark background (`Colors.SIDEBAR`)
- Falcon logo at top
- Navigation items vertically aligned
- Active item highlighted
- User profile at bottom

Use `SidebarButton` from `com.falcon.components.buttons` for navigation items.

---

## 8. Workspace

Workspace layout is **FINAL**.

**Contains:**

- Greeting
- Folder cards
- Storage card
- Last Backup card
- Activity card

Never rearrange these sections.

---

## 9. Launch Screen

The Launch Screen is **FINAL**.

**Contains only:**

- Falcon Logo
- Falcon Title
- Tagline
- Sign In button
- Create Account button

Centered vertically. Do not add extra information.

---

## 10. Login Screen

**Contains:**

- Back button
- Logo
- Welcome Back heading
- Username / Email field
- Password field
- Remember Me
- Forgot Password
- Sign In button
- Create Account link

Follow the finalized UI exactly.

---

## 11. Register Screen

**Contains:**

- Back button
- Logo
- Create Account heading
- Username
- Email
- Password
- Confirm Password
- Create Account button
- Already have an account link

---

## 12. Dashboard

The dashboard design has been finalized. Never redesign it.

**Keep exactly as approved:**

- Sidebar
- Greeting section
- Active folders
- Last Backup
- Storage
- Recent Activity

---

## 13. Icons

Icons must be:

- Minimal
- Line style
- Consistent size
- Blue or Gray

Do not mix icon styles.

Icons live in `src/main/resources/icons/`.

---

## 14. Images

Never invent illustrations.

**Only use:**

- Falcon logo
- Approved icons

Images live in `src/main/resources/images/`. Logo assets live alongside icons as provided in the finalized design.

---

## 15. UI Restrictions

**Do NOT:**

- Add new cards
- Add unnecessary statistics
- Add placeholder widgets
- Change spacing
- Change colors
- Change fonts
- Change alignment

Unless explicitly instructed.
