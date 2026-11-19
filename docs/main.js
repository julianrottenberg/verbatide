/* Verbatide landing page demo.
   One animated phone: idle -> recording -> working -> text -> reset.
   No dependencies, no network. Pauses itself under prefers-reduced-motion
   and can always be paused with the button. */

(function () {
  "use strict";

  var root = document.getElementById("demo");
  var bubble = document.getElementById("demo-bubble");
  var placeholder = document.getElementById("demo-placeholder");
  var text = document.getElementById("demo-text");
  var cursor = document.getElementById("demo-cursor");
  var send = document.getElementById("demo-send");
  var toggle = document.getElementById("demo-toggle");
  if (!root || !bubble || !placeholder || !text || !cursor || !send || !toggle) return;

  var spoken = "Running five minutes late. I'll send the summary when I get there.";
  var reduce = window.matchMedia("(prefers-reduced-motion: reduce)");

  var steps = [
    {
      ms: 900,
      apply: function () {
        bubble.className = "float-btn";
        placeholder.hidden = false;
        text.textContent = "";
        cursor.hidden = true;
        send.classList.remove("ready");
      }
    },
    {
      ms: 1700,
      apply: function () {
        bubble.className = "float-btn recording";
      }
    },
    {
      ms: 850,
      apply: function () {
        bubble.className = "float-btn working";
      }
    },
    {
      ms: 2600,
      apply: function () {
        bubble.className = "float-btn";
        placeholder.hidden = true;
        text.textContent = spoken;
        cursor.hidden = false;
        send.classList.add("ready");
      }
    },
    {
      ms: 2200,
      apply: function () {}
    },
    {
      ms: 1400,
      apply: function () {
        placeholder.hidden = false;
        text.textContent = "";
        cursor.hidden = true;
        send.classList.remove("ready");
      }
    }
  ];

  var index = 0;
  var timer = null;
  var startedAt = 0;
  var remaining = 0;
  var playing = false;

  function show(step) {
    step.apply();
  }

  function schedule(ms) {
    clearTimeout(timer);
    startedAt = Date.now();
    remaining = ms;
    timer = setTimeout(next, ms);
  }

  function next() {
    index = (index + 1) % steps.length;
    show(steps[index]);
    schedule(steps[index].ms);
  }

  function play() {
    if (playing) return;
    playing = true;
    root.classList.remove("is-paused");
    toggle.textContent = "Pause demo";
    if (remaining > 0 && index > 0) {
      schedule(remaining);
    } else {
      index = 0;
      show(steps[0]);
      schedule(steps[0].ms);
    }
  }

  function pause() {
    if (!playing) return;
    clearTimeout(timer);
    timer = null;
    remaining = Math.max(300, remaining - (Date.now() - startedAt));
    playing = false;
    root.classList.add("is-paused");
    toggle.textContent = "Play demo";
  }

  function idle() {
    clearTimeout(timer);
    timer = null;
    playing = false;
    index = 0;
    remaining = 0;
    root.classList.add("is-paused");
    show(steps[0]);
    toggle.textContent = "Play demo";
  }

  toggle.addEventListener("click", function () {
    if (playing) pause();
    else play();
  });

  var onChange = function () {
    if (reduce.matches) idle();
  };
  if (typeof reduce.addEventListener === "function") reduce.addEventListener("change", onChange);
  else if (typeof reduce.addListener === "function") reduce.addListener(onChange);

  if (reduce.matches) idle();
  else play();
})();
