// Hero video: plays muted (and loops) unless the visitor prefers reduced motion; the button restarts it with the
// startup theme.
const video = document.getElementById("startup");
const sound = document.getElementById("sound");
const still = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

if (video) {
  if (!still) video.play().catch(() => {});
  sound.addEventListener("click", () => {
    const on = sound.getAttribute("aria-pressed") !== "true";
    sound.setAttribute("aria-pressed", String(on));
    sound.textContent = on ? "Mute" : "Play with sound";
    video.muted = !on;
    if (on) {
      video.currentTime = 0;
      video.play().catch(() => {});
    } else if (still) {
      video.pause();
    }
  });
}
