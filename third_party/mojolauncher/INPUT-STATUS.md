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

The current `GameWindowSurface` on `feature/android-game-environment` is still
an EGL diagnostic surface that clears a color frame; it does not host Minecraft,
a GLFW window, or a game loop. That branch is owned by the parallel graphics
work. This branch deliberately does not modify it or attach input to the
launcher UI, which would steal touches from the launcher.

## Not yet verified

Android input events are compiled and the queue is host-tested, but actual
Minecraft key/mouse/gamepad behavior cannot be marked complete until the
renderer exposes the game surface and consumes the queue. A physical Android
test is still required.
