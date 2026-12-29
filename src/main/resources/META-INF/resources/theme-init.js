// Applies the saved colour theme before the page paints, so a person who chose dark does not see a light flash first.
// The same rule is applied by the theme switch (ThemeSwitch.java) when it is used. Failing (private window, blocked storage) is fine: the
// default is to follow the operating system.
(function () {
  var mode = 'system';

  try {
    mode = localStorage.getItem('prism-theme') || 'system';
  } catch (e) {
    mode = 'system';
  }

  var mq = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;
  var dark = mode === 'dark' || (mode === 'system' && mq && mq.matches);

  if (dark) {
    document.documentElement.setAttribute('theme', 'dark');
  }

  // while "system" is chosen, follow the operating system as it changes
  if (mq && mq.addEventListener) {
    mq.addEventListener('change', function (event) {
      var saved = 'system';

      try {
        saved = localStorage.getItem('prism-theme') || 'system';
      } catch (e) {
        saved = 'system';
      }

      if (saved === 'system') {
        if (event.matches) {
          document.documentElement.setAttribute('theme', 'dark');
        } else {
          document.documentElement.removeAttribute('theme');
        }
      }
    });
  }
})();
