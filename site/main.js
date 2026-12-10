// Hero video: plays muted (and loops) unless the visitor prefers reduced motion; the button restarts it with the
// startup theme. Button labels come from data-on / data-off (each page is in its own language).
const video = document.getElementById("startup");
const sound = document.getElementById("sound");
const still = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

if (video) {
  if (!still) video.play().catch(() => {});
  sound.addEventListener("click", () => {
    const on = sound.getAttribute("aria-pressed") !== "true";
    sound.setAttribute("aria-pressed", String(on));
    sound.textContent = on ? sound.dataset.on : sound.dataset.off;
    video.muted = !on;
    if (on) {
      video.currentTime = 0;
      video.play().catch(() => {});
    } else if (still) {
      video.pause();
    }
  });
}

// Language menu: close it when clicking elsewhere or pressing Escape.
const langs = document.querySelector(".langs");
if (langs) {
  document.addEventListener("click", (e) => { if (!langs.contains(e.target)) langs.open = false; });
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && langs.open) { langs.open = false; langs.querySelector("summary").focus(); }
  });
}
