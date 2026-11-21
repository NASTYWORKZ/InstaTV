// InstaTV placeholder bridge (replaced in Task 4): every action fails, every reply is empty.
(function () {
  if (window.InstaTV) return;
  function reply(kind) {
    try { InstaTVNative.post(kind, '[]'); } catch (e) {}
  }
  window.InstaTV = {
    act: function (name) { return false; },
    comments: function () { reply('comments'); },
    collections: function () { reply('collections'); },
    playlist: function () { reply('playlist'); }
  };
})();
