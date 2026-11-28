# Immersive Room Mode · Projector Edition

## Set up a session

1. On the INFINITY home screen, select **Projector**. With a remote, press **Back** from the home filmstrip to focus the header, then navigate to **Projector**. You can also open it from Options.
2. Choose a themed collection and scene. Each row identifies whether the scene is a video or a still image. The **⋯** menu opens credits, Favorites and playlist controls.
3. During playback, tap or click the picture or press OK. Choose **Picture** to set framing and calibration, **Play** for sequencing and the sleep timer, or **Sound** for video mute and nature audio.
4. Choose **Hide controls** or leave the panel idle for eight seconds. Back returns from the picture to the library. The sleep timer ends the room session and leaves Android's screen timeout in control.

## Projection and playback

- **Fit** preserves the whole frame, **Fill** covers the screen while preserving aspect ratio, **Stretch** fills both axes, and **Crop** starts 20% closer than Fill. Zoom and position apply after framing.
- Wall starts at 0° and Ceiling starts at 180°. Both profiles independently remember framing, alignment, mirror and color settings.
- The optional circular fisheye effect warps the picture for compatible optics. Fulldome images are already mapped. Start with their fisheye effect off. The lens, throw distance and projection surfaces determine physical coverage.
- Auto follows the display mode active when the session starts. The 720p, 1080p and 4K options request an available Android display mode and cap stream selection. Actual output depends on the connected display, firmware, codec and available encode. Still scenes use bounded textures up to 1920 pixels on the longest side.
- Loop uses Media3 same-item repeat for videos. Sequential and Random advance across the current category or playlist. Still duration applies to automatic scene switching. Network buffering, timestamps and decoders can affect gapless looping.
- The room keeps the screen awake only during the session. Backgrounding releases the decoder and nature audio, and saves playback position.

## Media credits

Each scene's **Source and license** view lists the title, creator, license and source. The catalog records these fields in `app/src/main/assets/projector-scenes.json`. The free sources include Wikimedia Commons, NASA Goddard, NOAA, and NSF NOIRLab collections. Availability and playable resolutions can change at the source. YouTube searches open externally and use the provider's controls.

Two scenes are included for offline use.

- **Skógafoss waterfall in Iceland**, Alexander Grebenkov. The original WebM is unmodified. [Source](https://commons.wikimedia.org/wiki/File:Sk%C3%B3gafoss_waterfall_in_Iceland.webm) · [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/)
- **Painting the Night Sky above Rubin (Fulldome)**, RubinObs/NOIRLab/SLAC/NSF/DOE/AURA/P. Horálek (Institute of Physics in Opava). Uses the publisher's screen-size JPEG. [Source and attribution](https://commons.wikimedia.org/wiki/File:Painting_the_Night_Sky_above_Rubin_(Fulldome)_(noirlab2521y).jpg) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)

Rain, surf and wind are original synthesized loops. Regenerate their WAV assets with `python scripts/make-projector-ambience.py`.
