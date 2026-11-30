// Single-file library. Counts exact string values in first-seen order.
const valueCounts = (() => {
  function count(values) {
    if (!Array.isArray(values)) throw new TypeError('expected an array of strings');
    const counts = new Map();
    for (const value of values) {
      if (typeof value !== 'string') throw new TypeError('expected a string value');
      counts.set(value, (counts.get(value) || 0) + 1);
    }
    return Array.from(counts, ([value, count]) => ({value, count}));
  }
  return {count};
})();
