<template>
  <svg
    :width="width"
    :height="height"
    :viewBox="`0 0 ${width} ${height}`"
    class="spend-spline"
    aria-label="消耗趋势曲线"
  >
    <defs>
      <linearGradient id="cobaltFill" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#2563eb" stop-opacity="0.22" />
        <stop offset="100%" stop-color="#2563eb" stop-opacity="0" />
      </linearGradient>
      <linearGradient id="amberFill" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#e5951a" stop-opacity="0.24" />
        <stop offset="100%" stop-color="#e5951a" stop-opacity="0" />
      </linearGradient>
    </defs>

    <path :d="amberAreaPath" fill="url(#amberFill)" />
    <path :d="cobaltAreaPath" fill="url(#cobaltFill)" />
    <path :d="amberLinePath" fill="none" stroke="#e5951a" stroke-width="2" stroke-linecap="round" />
    <path :d="cobaltLinePath" fill="none" stroke="#2563eb" stroke-width="2" stroke-linecap="round" />
  </svg>
</template>

<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    financeSeries?: number[]
    rndSeries?: number[]
    width?: number
    height?: number
  }>(),
  {
    financeSeries: () => [0.15, 0.32, 0.55, 0.42, 0.68, 0.92],
    rndSeries: () => [0.1, 0.25, 0.48, 0.72, 0.58, 0.62],
    width: 148,
    height: 36,
  }
)

function buildSmoothPath(values: number[], w: number, h: number): { line: string; area: string } {
  const safe = values.length >= 2 ? values : [0.1, 0.1]
  const maxVal = Math.max(...safe, 0.0001)
  const padY = 5
  const usableH = h - padY * 2
  const stepX = w / (safe.length - 1)
  const pts = safe.map((v, i) => ({
    x: i * stepX,
    y: h - padY - (Math.max(0, v) / maxVal) * usableH,
  }))

  let line = `M ${pts[0].x.toFixed(1)} ${pts[0].y.toFixed(1)}`
  for (let i = 1; i < pts.length; i++) {
    const prev = pts[i - 1]
    const curr = pts[i]
    const cx = ((prev.x + curr.x) / 2).toFixed(1)
    line += ` C ${cx} ${prev.y.toFixed(1)}, ${cx} ${curr.y.toFixed(1)}, ${curr.x.toFixed(1)} ${curr.y.toFixed(1)}`
  }
  const area = `${line} L ${w} ${h} L 0 ${h} Z`
  return { line, area }
}

const amberPaths = computed(() => buildSmoothPath(props.financeSeries, props.width, props.height))
const cobaltPaths = computed(() => buildSmoothPath(props.rndSeries, props.width, props.height))

const amberLinePath = computed(() => amberPaths.value.line)
const amberAreaPath = computed(() => amberPaths.value.area)
const cobaltLinePath = computed(() => cobaltPaths.value.line)
const cobaltAreaPath = computed(() => cobaltPaths.value.area)
</script>

<style scoped>
.spend-spline {
  display: block;
  overflow: visible;
}
</style>
