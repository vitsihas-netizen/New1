# Product Requirements Document (PRD): Automated Arrow Puzzle Solver

## 1. Project Overview
* **Objective:** Build an Android application that automatically solves grid-based directional arrow puzzles (like the "Arrow Puzzle" game) in real-time by analyzing the screen, determining the valid unblocked sequence of moves, and executing automated touch gestures.
* **Target Platform:** Android (API Level 26+ / Android 8.0 Oreo and above, as `AccessibilityService.takeScreenshot()` and `dispatchGesture()` require modern APIs; note: `takeScreenshot()` requires API 30+, otherwise `MediaProjection` API is needed).
* **Language/Tech Stack:** Kotlin, Android SDK, OpenCV for Android (for image processing), Coroutines (for asynchronous processing).

---

## 2. Core System Architecture & Permissions

### 2.1 Required Android Permissions
1. **`SYSTEM_ALERT_WINDOW` (Display over other apps):** To render a floating control overlay (Start, Stop, Pause, Status indicator) on top of the game.
2. **`BIND_ACCESSIBILITY_SERVICE`:** The core engine permission. Used to dispatch programmatic tap gestures onto the game board without root access.
3. **Screen Capture Permission (`MediaProjection` API or Android 11+ `AccessibilityService.takeScreenshot`):** To capture real-time frames of the puzzle board for computer vision analysis.

### 2.2 Application Components
* **`MainActivity`:** Setup screen to guide the user through granting Overlay, Accessibility, and Screen Capture permissions, plus configuration settings (e.g., tap delay speed).
* **`FloatingOverlayService`:** A foreground service managing a lightweight floating widget (bubble/bar) with `Play`, `Pause`, and `Close` buttons.
* **`PuzzleSolverAccessibilityService`:** Extends `AccessibilityService`. Handles screen capture triggers and executes `Path` gestures via `dispatchGesture()`.
* **`VisionProcessor` (OpenCV Module):** Extracts the puzzle bounding box, segments individual arrow/line entities, and determines their coordinates and pointing directions.
* **`PuzzleSolverEngine` (Algorithm Module):** Represents the board state as a directed dependency graph and calculates the valid sequence of taps.

---

## 3. Functional Requirements

### 3.1 Dynamic Board & Shape Detection (Computer Vision)
Because every level features different outer shapes (squares, diamonds, irregular polygons, varied grid sizes) and interlocking winding paths, the vision system must not rely on hardcoded grid dimensions:
1. **Region of Interest (ROI) Cropping:** 
   * Crop out the top UI header (Level number, hearts, settings) and bottom UI/ad banner.
   * Dynamically detect the bounding box of the active puzzle lines using grayscale thresholding and contour detection (`Imgproc.findContours`).
2. **Entity Segmentation (Connected Components):**
   * Convert the ROI to a binary (black and white) image.
   * Since each arrow is a continuous dark line ending in a triangle/arrowhead, use `Imgproc.connectedComponentsWithStats` to isolate every distinct arrow entity on the board, regardless of how long or winding its path is.
3. **Arrowhead & Direction Detection:**
   * For each isolated component (arrow):
     * Identify the **tail** (flat/rounded end) and the **head** (triangular tip). This can be done using morphological operations (erosion/dilation to isolate the wider arrowhead from the thin line) or corner detection (Shi-Tomasi / Harris corners) to find the cluster of vertices forming the triangle tip.
     * Calculate the **exit vector** (Up, Down, Left, Right) based on the orientation of the arrowhead relative to the final segment of its shaft.
     * Record a valid **tap coordinate** $(x, y)$ on the body/head of that arrow.

### 3.2 Pathfinding & Dependency Resolution (The Solver Algorithm)
In this game, tapping an arrow causes it to slide forward in the direction it is pointing until it exits the board—*provided no other arrow is blocking its path*.
1. **Raycasting / Collision Modeling:**
   * For every detected arrow $A_i$, project a virtual ray from its arrowhead in its exit direction to the edge of the puzzle bounding box.
   * Check if this ray intersects the bounding pixels of any other arrow $A_j$.
   * If $A_i$'s exit ray hits $A_j$, then $A_i$ is **blocked by** $A_j$ ($A_j \rightarrow A_i$).
2. **Topological Sort / Iterative Removal:**
   * Find all arrows that currently have **zero blockers** (clear path to the edge).
   * Add these unblocked arrows to the execution queue.
   * Virtually "remove" them from the board state, update the blocker dependencies of remaining arrows, and repeat until all arrows are queued.
   * *(Fallback/Error Handling)*: If a circular dependency is detected due to a misread arrowhead, fall back to tapping the clearest available arrow and re-scanning the screen.

### 3.3 Automated Execution (Auto-Clicker)
1. Take the ordered list of $(x, y)$ coordinates from the Solver Engine.
2. Iterate through the coordinates and trigger `dispatchGesture()` with a brief tap duration (e.g., `20ms`–`50ms`).
3. Include a configurable delay between taps (e.g., `150ms`–`300ms`) so the game's slide-out animation completes and doesn't register accidental overlaps or lose a heart.
4. **Re-verification Loop:** Optionally re-capture the screen every $N$ moves (or if a heart count decreases) to ensure synchronization with the live game state.

---

## 4. Non-Functional Requirements & Edge Cases
* **Performance:** Screen capture, OpenCV parsing, and graph resolution for a complex level (like Level 69 with ~100+ arrows) should execute in under `500ms`.
* **Fail-Safe Stop:** If the user touches the screen manually or taps the floating "Stop" button, immediately cancel all pending coroutines and gesture queues.
* **Resolution Independence:** All ROI cropping and coordinate mappings must use relative screen percentages rather than hardcoded pixel values so the app works across different Android screen sizes.

---

## 5. Recommended Implementation Roadmap for AI Code Generation
When prompting an AI to build this step-by-step, generate it in the following order:
1. **Step 1:** Android project setup with `OverlayService` and `AccessibilityService` boilerplate (verify it can draw a floating button and perform a test tap).
2. **Step 2:** Implement `takeScreenshot()` inside the `AccessibilityService` to capture a `Bitmap` on button press.
3. **Step 3:** Integrate OpenCV and write the `VisionProcessor` class to isolate connected components and detect arrowhead vectors.
4. **Step 4:** Write the `PuzzleSolverEngine` raycasting/dependency solver and connect it to the gesture dispatcher.