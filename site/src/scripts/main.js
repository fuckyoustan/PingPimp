/* PingPimp site interactions. Theme and mobile navigation are small native
   controls; animated page content is owned by Framer Motion islands. */
(function () {
  var root = document.documentElement;
  var themeButton = document.getElementById('theme');
  var themeColor = document.querySelector('meta[name="theme-color"]');
  function currentTheme() {
    return root.getAttribute('data-theme') || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  }
  function updateThemeIcon() {
    themeButton.firstElementChild.textContent = currentTheme() === 'dark' ? 'light_mode' : 'dark_mode';
    if (themeColor) themeColor.setAttribute('content', currentTheme() === 'dark' ? '#0e1415' : '#f5fafb');
  }
  updateThemeIcon();
  themeButton.addEventListener('click', function () {
    var next = currentTheme() === 'dark' ? 'light' : 'dark';
    root.setAttribute('data-theme', next);
    try { localStorage.setItem('pp-theme', next); } catch (error) { }
    updateThemeIcon();
  });

  var menuButton = document.getElementById('menu');
  var links = document.getElementById('links');
  function closeMenu() {
    links.classList.remove('open');
    menuButton.setAttribute('aria-expanded', 'false');
    menuButton.firstElementChild.textContent = 'menu';
  }
  menuButton.addEventListener('click', function () {
    var open = links.classList.toggle('open');
    menuButton.setAttribute('aria-expanded', open);
    menuButton.firstElementChild.textContent = open ? 'close' : 'menu';
  });
  links.addEventListener('click', function (event) { if (event.target.closest('a')) closeMenu(); });
  document.addEventListener('keydown', function (event) {
    if (event.key === 'Escape' && links.classList.contains('open')) { closeMenu(); menuButton.focus(); }
  });

  var header = document.getElementById('hd');
  function updateHeader() { header.classList.toggle('scrolled', window.scrollY > 8); }
  window.addEventListener('scroll', updateHeader, { passive: true });
  updateHeader();
})();
