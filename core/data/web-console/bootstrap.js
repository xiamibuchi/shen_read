// Eruda needs storage even when loadData creates an opaque origin. Never replace working page storage.
(function () {
  ['localStorage', 'sessionStorage'].forEach(function (name) {
    try { window[name].getItem('__eruda_probe'); }
    catch (error) {
      var data = Object.create(null);
      Object.defineProperty(window, name, {configurable: true, value: {
        getItem: function (key) { return Object.prototype.hasOwnProperty.call(data, key) ? data[key] : null; },
        setItem: function (key, value) { data[key] = String(value); },
        removeItem: function (key) { delete data[key]; },
        clear: function () { data = Object.create(null); },
        key: function (index) { return Object.keys(data)[index] || null; },
        get length() { return Object.keys(data).length; }
      }});
    }
  });
})();
