/* Rebuilds the breadcrumb from the highlighted sidebar entry.
   Antora writes the breadcrumb at build time from the first navigation entry that
   points at the page. When several entries point at the same page, the breadcrumb
   can name a branch that is unrelated to the one the sidebar highlights. This
   script replaces the static breadcrumb with one built from the highlighted entry,
   and updates it when the fragment changes. */
;(function () {
  'use strict'
  var list = document.querySelector('.breadcrumbs ul')
  if (!list) return

  function own (li) {
    return li.querySelector(':scope > .nav-link, :scope > .nav-text')
  }

  function sync () {
    var item = document.querySelector('.nav-item.is-current-page')
    if (!item) return
    var trail = []
    for (; item && item.classList.contains('nav-item'); item = item.parentNode.parentNode) {
      var label = own(item)
      if (label) trail.unshift(label)
    }
    if (!trail.length) return
    while (list.children.length > 1) list.removeChild(list.lastChild)
    trail.forEach(function (label) {
      var crumb = document.createElement('li')
      if (label.href) {
        var link = document.createElement('a')
        link.href = label.href
        link.textContent = label.textContent
        crumb.appendChild(link)
      } else {
        crumb.textContent = label.textContent
      }
      list.appendChild(crumb)
    })
  }

  sync()
  window.addEventListener('hashchange', function () { window.setTimeout(sync, 0) })
})()
