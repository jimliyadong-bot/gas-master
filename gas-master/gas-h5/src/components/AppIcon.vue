<template>
  <svg :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">
    <path v-for="(d, index) in paths[name] || paths.station" :key="index" :d="d" />
  </svg>
</template>

<script setup>
defineProps({ name: { type: String, default: 'station' }, size: { type: [Number, String], default: 24 } })
const paths = {
  flame: ['M12 2.5c1.2 4.8-4.8 6.2-4.8 11.2a5.2 5.2 0 0 0 10.4 0c0-2.3-1.2-4.4-3.1-6.2 0 2.9-2 4-2 4s1.9-5-.5-9Z'],
  home: ['m3 10.5 9-7.5 9 7.5', 'M5.5 9.5V20a1 1 0 0 0 1 1h3.5v-5.5a1 1 0 0 1 1-1h2a1 1 0 0 1 1 1V21h3.5a1 1 0 0 0 1-1V9.5'],
  station: ['M4 21V5a2 2 0 0 1 2-2h7a2 2 0 0 1 2 2v16', 'M2 21h15', 'M7 7h5v4.5H7Z', 'm18 5 3 3v8.5a2 2 0 0 1-4 0V14h-2', 'M18 5v4h3'],
  order: ['M6 3h12v18l-3-2-3 2-3-2-3 2V3Z', 'M9 8h6', 'M9 12h6', 'M9 16h3.5'],
  user: ['M16 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z', 'M4 20.5v-1.5a7 7 0 0 1 14 0v1.5'],
  phone: ['M7.5 2.5h9a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2Z', 'M10 5.5h4', 'M11.5 18h1'],
  scan: ['M7.5 3.5H4a1 1 0 0 0-1 1V8', 'M16.5 3.5H20a1 1 0 0 1 1 1V8', 'M3 16v3.5a1 1 0 0 0 1 1h3.5', 'M21 16v3.5a1 1 0 0 1-1 1h-3.5', 'M4.5 12h15', 'M7.5 7.5h2v2h-2Z', 'M14.5 7.5h2v2h-2Z', 'M7.5 14.5h2v2h-2Z', 'M14.5 14.5h2v2h-2Z'],
  ticket: ['M3 6.5a1.5 1.5 0 0 1 1.5-1.5h15A1.5 1.5 0 0 1 21 6.5V10a2 2 0 0 0 0 4v3.5a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 17.5V14a2 2 0 0 0 0-4V6.5Z', 'M14.5 5.5v2', 'M14.5 11v2', 'M14.5 16.5v2'],
  staff: ['M4 7.5h16a1 1 0 0 1 1 1V19a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8.5a1 1 0 0 1 1-1Z', 'M9 7.5V5a1.5 1.5 0 0 1 1.5-1.5h3A1.5 1.5 0 0 1 15 5v2.5', 'M3 12.5h18', 'M10 12.5v2.5h4v-2.5'],
  stock: ['m3.5 7.5 8.5-4 8.5 4-8.5 4-8.5-4Z', 'M3.5 7.5v9l8.5 4 8.5-4v-9', 'M12 11.5v9', 'M7.5 5.5 16 9.5v3.5'],
  shield: ['m12 3 8 3v6c0 5-8 9-8 9s-8-4-8-9V6l8-3Z', 'm8.5 12 2.5 2.5 4.8-5.2'],
  arrow: ['M5 12h14', 'm13 6 6 6-6 6'],
  chevron: ['m9 6 6 6-6 6'],
  plus: ['M12 5v14', 'M5 12h14'],
  clock: ['M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z', 'M12 7v5l3.2 2'],
  check: ['m5 12.5 4.2 4.2L19 7'],
  refresh: ['M20 6v5.5h-5.5', 'M4 18v-5.5h5.5', 'M6.2 9A7.5 7.5 0 0 1 19 8.3L20 11.5', 'M17.8 15A7.5 7.5 0 0 1 5 15.7L4 12.5'],
  zap: ['M13 2.5 4.5 13h6.5l-1 8.5L19.5 11H13l0-8.5Z'],
  badge: ['M12 3.5 14.3 6h3.2v3.2L20 11.5l-2.5 2.3V17h-3.2L12 19.5 9.7 17H6.5v-3.2L4 11.5l2.5-2.3V6h3.2L12 3.5Z', 'm9.2 11.6 1.8 1.9 3.8-4']
}
</script>
