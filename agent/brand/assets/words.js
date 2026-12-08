// Puts the page in the host's language as it's drawn (ADR 0066, brand/src/words.rs): WORDS is English to the translation, with
// {0} for what changes. Only text the page shows and the attributes a screen reader says; never what the host types.
(function () {
  "use strict";
  var SAID = ["aria-label", "title", "placeholder"];
  var sentences = Object.keys(WORDS)
    .filter(function (english) { return english.indexOf("{") >= 0; })
    .sort(function (a, b) { return b.length - a.length; })
    .map(function (english) {
      var holes = [];
      var pattern = english.split(/\{(\d)\}/).map(function (part, i) {
        if (i % 2) { holes.push(part); return "([\\s\\S]+?)"; }
        return part.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
      }).join("");
      return { pattern: new RegExp("^" + pattern + "$"), holes: holes, to: WORDS[english] };
    });
  var own = Object.prototype.hasOwnProperty;
  function say(english, depth) {
    if (own.call(WORDS, english)) return WORDS[english];
    for (var i = 0; depth < 4 && i < sentences.length; i++) {
      var found = sentences[i].pattern.exec(english);
      if (found) {
        return sentences[i].to.replace(/\{(\d)\}/g, function (whole, hole) {
          var at = sentences[i].holes.indexOf(hole);
          return at < 0 ? whole : say(found[at + 1], depth + 1);
        });
      }
    }
    return english;
  }
  function text(node) {
    var bare = node.data.trim();
    var said = bare && say(bare, 0);
    if (bare && said !== bare) node.data = node.data.replace(bare, function () { return said; });
  }
  function element(node) {
    SAID.forEach(function (name) {
      var value = node.getAttribute(name);
      var said = value && say(value, 0);
      if (value && said !== value) node.setAttribute(name, said);
    });
    if (node.tagName !== "SCRIPT" && node.tagName !== "STYLE") node.childNodes.forEach(any);
  }
  function any(node) {
    if (node.nodeType === 3) text(node);
    else if (node.nodeType === 1) element(node);
  }
  new MutationObserver(function (changes) {
    changes.forEach(function (change) {
      if (change.type === "childList") change.addedNodes.forEach(any);
      else if (change.type === "characterData") text(change.target);
      else element(change.target);
    });
  }).observe(document.body, { childList: true, characterData: true, subtree: true, attributes: true, attributeFilter: SAID });
  any(document.body);
})();
