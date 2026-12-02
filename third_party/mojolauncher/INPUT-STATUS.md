# Android game input — integration status

## Implemented in this branch

- `AndroidGameInputBridge`: adapts Android touch, mouse, wheel, keyboard,
  Android Back/Escape, gamepad buttons and joystick axes to `GameInputSink`.
- Held keys/buttons/axes are released when the game view loses focus or the
  controller is reset.
- `GameInputQueue`: bounded, thread-safe queue from Android UI callbacks to
  the game/render thread; high-frequency motion/axis samples are coalesced.
- `GameInputController`: session facade to attach the bridge to the actual
  game view and drain events in bounded batches.
- `GameInputQueueSelfTest`: verifies ordering, coalescing, capacity, invalid
  samples and bounded draining. Included in the Java 8 host self-test workflow.

## Required renderer contract

The renderer must create a real game surface and, for that same surface:

1. Construct one `GameInputController` for the game session.
2. Call `controller.attach(gameSurface)` after the view is created.
3. Drain `controller.drainTo(...)` on the game/render thread and translate
   each event into the active LWJGL/GLFW input backend.
4. Call `controller.reset()` before the surface/session is destroyed.

The `GameWindowSurface` on `feature/android-game-environment` now owns a
`GameInputController` attached directly to its SurfaceView. It exposes
`drainGameInput()` for a future game/render loop to consume normalized events.
It remains an EGL diagnostic surface: no Minecraft/GLFW/LWJGL event consumer or
game loop is connected yet. Input is deliberately not attached to the launcher
UI, which would steal touches from the launcher.

## Not yet verified

Android input events are attached to the dedicated GameWindowSurface and the
queue is host-tested. Actual Minecraft key/mouse/gamepad behavior is not complete
until the JVM game loop drains the queue and maps events into GLFW/LWJGL. A
physical Android test is still required.
