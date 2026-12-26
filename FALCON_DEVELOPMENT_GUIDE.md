# Falcon Development Guide

> **Permanent source of truth for the Falcon project.**  
> Read this document before starting any development task.

---

## 1. Project Overview

| Field | Value |
|-------|-------|
| **Project Name** | Falcon |
| **Description** | Falcon is a Java Swing desktop application for automatic file backup, version history management, and file sharing. |
| **Purpose** | Provide a lightweight desktop solution that automatically creates backups, maintains file versions, and allows restoration of previous versions. |
| **Deployment** | Windows Desktop Application (`.exe`) |

> **This is NOT a web application.**

---

## 2. Tech Stack

| Category | Technology |
|----------|------------|
| **Programming Language** | Java |
| **GUI** | Java Swing |
| **Build Tool** | Maven |
| **Database** | SQLite |
| **Packaging** | jpackage |

---

## 3. Development Philosophy

Follow these rules throughout the project:

- Write code that can easily be understood by a second-year diploma IT student.
- Prefer readable code over clever code.
- Avoid overengineering.
- Avoid unnecessary design patterns.
- Keep classes small.
- Keep methods small.
- Reuse components whenever possible.
- Comment only where necessary.
- Never sacrifice readability.

## Stop Rule

After completing the requested feature:

- Stop immediately.
- Do not continue to the next feature.
- Do not improve unrelated code.
- Do not redesign UI.
- Wait for the next instruction.

---

## 4. Current Project Structure

All source code lives under `src/main/java/com/falcon/`. Do not suggest restructuring unless explicitly instructed.

```
com/falcon/
├── app/
├── components/
│   ├── buttons/
│   ├── containers/
│   └── inputs/
├── database/
├── models/
├── services/
├── ui/
│   ├── auth/
│   ├── workspace/
│   ├── sharing/
│   ├── timeline/
│   ├── restore/
│   ├── settings/
│   └── theme/
└── utils/
```

Resources live under `src/main/resources/`:

```
resources/
├── fonts/
├── icons/
└── images/
```

| Package / Folder | Responsibility |
|------------------|----------------|
| `app` | Application entry point and startup |
| `components` | Reusable Swing UI components |
| `database` | SQLite connection and data access |
| `models` | Data model classes |
| `services` | Business logic |
| `ui` | Screen-level frames and panels |
| `utils` | Shared helper utilities |

---

## 5. UI Rules

The UI has already been finalized.

**Rules:**

- Never redesign the UI.
- Never modify spacing.
- Never change colors.
- Never replace icons.
- Never add extra widgets.
- Follow the provided UI images exactly.
-Never use placeholder colors or placeholder components

If something is unclear, ask before implementing.

---

## 6. Coding Rules

- Never use null layout.
- Never use absolute positioning.
- Use proper Swing Layout Managers.
- Separate UI from business logic.
- UI classes must never execute SQL.
- Database operations belong inside the database/services layer.

## Component Rules

All reusable UI elements must be created as custom Falcon components.

Examples:

- FalconButton
- FalconTextField
- FalconPanel
- FalconLabel
- FalconPasswordField
- FalconCard

Never duplicate styling directly inside screens.

If multiple screens require the same component, create or reuse an existing Falcon component.

---

## 7. Scope Rules

**Do NOT:**

- Add new features.
- Rename packages.
- Rename classes.
- Move files.
- Change architecture.

Unless explicitly instructed.

---

## 8. Development Workflow

Every task follows this sequence:

1. Read this document.
2. Understand the task.
3. Implement only the requested feature.
4. Compile.
5. Fix compile errors.
6. Stop.

Never continue implementing additional features.

---

## 9. Screen Development Order

Follow this exact order. Do not skip.

| Order | Screen |
|-------|--------|
| 1 | Launch Screen |
| 2 | Login Screen |
| 3 | Register Screen |
| 4 | Workspace Dashboard |
| 5 | Timeline |
| 6 | Restore |
| 7 | Sharing |
| 8 | Settings |

---

## 10. Git Rules

After each completed feature:

1. Compile
2. Test
3. Commit

Use small commits.

---

## 11. AI Rules

Always prefer simple Java.

**Avoid:**

- Reflection
- Dependency Injection
- Generic repositories
- Factory patterns
- Complex inheritance
- Unnecessary abstractions

Build the project as a college capstone, not as an enterprise software product.
