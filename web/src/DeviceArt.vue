<script setup>
import { categoryLabel } from './display.js'

defineProps({
  category: { type: String, default: 'phone' },
  variant: { type: String, default: 'card' }, // 'card' | 'preview' | 'drawer' | 'icon'
  conditionLabel: { type: String, default: '' },
  specBadge: { type: String, default: '' }
})
</script>

<template>
  <!-- Compact inline icon for category switchers -->
  <span v-if="variant === 'icon'" class="device-icon-svg" aria-hidden="true">
    <svg v-if="category === 'phone'" viewBox="0 0 28 28" fill="none" xmlns="http://www.w3.org/2000/svg">
      <rect x="7" y="2.5" width="14" height="23" rx="3" stroke="currentColor" stroke-width="1.5" />
      <line x1="12" y1="5.5" x2="16" y2="5.5" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" />
      <rect x="9.5" y="8" width="9" height="13" rx="1" stroke="currentColor" stroke-width="1.1" opacity="0.45" />
      <line x1="12" y1="23" x2="16" y2="23" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" opacity="0.7" />
    </svg>
    <svg v-else-if="category === 'pad'" viewBox="0 0 28 28" fill="none" xmlns="http://www.w3.org/2000/svg">
      <rect x="3.5" y="6" width="21" height="16.5" rx="2.6" stroke="currentColor" stroke-width="1.5" />
      <rect x="6" y="8.5" width="16" height="11.5" rx="1" stroke="currentColor" stroke-width="1.1" opacity="0.45" />
      <circle cx="14" cy="7.2" r="0.7" fill="currentColor" opacity="0.8" />
      <path d="M9.5 3.5H18.5" stroke="currentColor" stroke-width="1.3" stroke-linecap="round" opacity="0.75" />
    </svg>
    <svg v-else viewBox="0 0 28 28" fill="none" xmlns="http://www.w3.org/2000/svg">
      <rect x="4.5" y="5" width="19" height="13.5" rx="2" stroke="currentColor" stroke-width="1.5" />
      <rect x="7" y="7.5" width="14" height="8.5" rx="0.8" stroke="currentColor" stroke-width="1.1" opacity="0.45" />
      <path d="M2 20.5H26" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
      <path d="M11.5 20.5H16.5" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" />
    </svg>
  </span>

  <!-- Editorial drafting-sheet hardware illustration -->
  <div v-else class="device-stage" :class="[`stage-${variant}`, `cat-${category}`]" aria-hidden="true">
    <div class="stage-meta-top">
      <span class="stage-cat-pill">{{ categoryLabel(category) }}</span>
      <span v-if="conditionLabel" class="stage-cond-pill">{{ conditionLabel }}</span>
    </div>

    <!-- Phone orthographic technical drawing (front chassis + dual-lens rear silhouette) -->
    <svg
      v-if="category === 'phone'"
      class="device-svg device-svg-phone"
      viewBox="0 0 240 132"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
    >
      <!-- Technical alignment crosshairs -->
      <line x1="22" y1="66" x2="34" y2="66" stroke="#C9CEC7" stroke-width="1" />
      <line x1="206" y1="66" x2="218" y2="66" stroke="#C9CEC7" stroke-width="1" />
      <line x1="48" y1="118" x2="192" y2="118" stroke="#DFE2DC" stroke-width="1" />

      <!-- Rear panel silhouette with dual camera plateau -->
      <g transform="translate(124, 22)">
        <rect x="0" y="0" width="54" height="92" rx="10" fill="#F6F7F4" stroke="#B7BDB6" stroke-width="1.25" />
        <rect x="7" y="7" width="24" height="24" rx="6" fill="#FFFFFF" stroke="#B7BDB6" stroke-width="1.1" />
        <circle cx="14.5" cy="14.5" r="4.3" fill="#2A2F2D" />
        <circle cx="14.5" cy="14.5" r="1.8" fill="#5D7E6E" />
        <circle cx="23.5" cy="23.5" r="4.3" fill="#2A2F2D" />
        <circle cx="23.5" cy="23.5" r="1.8" fill="#5D7E6E" />
        <circle cx="24" cy="13.5" r="1.7" fill="#D4D9D2" />
        <circle cx="14.5" cy="24" r="1" fill="#A6ADA7" />
        <circle cx="27" cy="48" r="3.2" stroke="#D1D6CE" stroke-width="1" />
      </g>

      <!-- Front primary chassis -->
      <g transform="translate(68, 13)">
        <!-- Side buttons -->
        <line x1="-1.5" y1="24" x2="-1.5" y2="34" stroke="#8A918C" stroke-width="1.6" stroke-linecap="round" />
        <line x1="-1.5" y1="39" x2="-1.5" y2="49" stroke="#8A918C" stroke-width="1.6" stroke-linecap="round" />
        <line x1="65.5" y1="28" x2="65.5" y2="43" stroke="#8A918C" stroke-width="1.6" stroke-linecap="round" />

        <!-- Outer titanium frame -->
        <rect x="0" y="0" width="64" height="104" rx="11" fill="#FFFFFF" stroke="#1E2321" stroke-width="1.6" />
        <!-- Inner display -->
        <rect x="4.5" y="4.5" width="55" height="95" rx="7.5" fill="#F8F9F6" stroke="#D5DAD3" stroke-width="1" />
        <!-- Top earpiece / camera pill -->
        <rect x="23" y="8.5" width="18" height="4" rx="2" fill="#1E2321" />
        <!-- Minimalist Swiss display wireframe -->
        <rect x="11" y="21" width="18" height="3" rx="1.5" fill="#184232" />
        <rect x="11" y="28" width="42" height="22" rx="3" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
        <line x1="16" y1="36" x2="36" y2="36" stroke="#C9CEC7" stroke-width="1.4" stroke-linecap="round" />
        <line x1="16" y1="42" x2="29" y2="42" stroke="#DCE0D9" stroke-width="1.4" stroke-linecap="round" />
        <rect x="11" y="56" width="19" height="19" rx="3" fill="#EDF4F0" stroke="#C5DBD0" stroke-width="1" />
        <rect x="34" y="56" width="19" height="19" rx="3" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
        <line x1="11" y1="83" x2="53" y2="83" stroke="#E5E7E3" stroke-width="1" />
        <!-- Home indicator -->
        <rect x="23" y="93" width="18" height="2" rx="1" fill="#9DA49F" />
      </g>
    </svg>

    <!-- Pad orthographic technical drawing (slim landscape slate + magnetic stylus) -->
    <svg
      v-else-if="category === 'pad'"
      class="device-svg device-svg-pad"
      viewBox="0 0 240 132"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
    >
      <!-- Technical alignment crosshairs -->
      <line x1="20" y1="66" x2="32" y2="66" stroke="#C9CEC7" stroke-width="1" />
      <line x1="208" y1="66" x2="220" y2="66" stroke="#C9CEC7" stroke-width="1" />
      <line x1="40" y1="117" x2="200" y2="117" stroke="#DFE2DC" stroke-width="1" />

      <!-- Top magnetic stylus -->
      <g transform="translate(80, 10)">
        <path
          d="M2.5 0H71L78 2.4L71 4.8H2.5C1.1 4.8 0 3.7 0 2.4C0 1.1 1.1 0 2.5 0Z"
          fill="#FFFFFF"
          stroke="#1E2321"
          stroke-width="1.25"
          stroke-linejoin="round"
        />
        <line x1="65" y1="0.6" x2="65" y2="4.2" stroke="#C9CEC7" stroke-width="1" />
        <line x1="16" y1="2.4" x2="54" y2="2.4" stroke="#B7BDB6" stroke-width="1" stroke-linecap="round" />
        <!-- Magnetic dock ticks -->
        <line x1="28" y1="7.2" x2="36" y2="7.2" stroke="#9DA49F" stroke-width="1" stroke-linecap="round" />
        <line x1="44" y1="7.2" x2="52" y2="7.2" stroke="#9DA49F" stroke-width="1" stroke-linecap="round" />
      </g>

      <!-- Side buttons on top-left bezel -->
      <line x1="59" y1="19.5" x2="68" y2="19.5" stroke="#8A918C" stroke-width="1.5" stroke-linecap="round" />
      <line x1="72" y1="19.5" x2="79" y2="19.5" stroke="#8A918C" stroke-width="1.5" stroke-linecap="round" />

      <!-- Outer precision aluminum frame -->
      <rect x="48" y="21" width="144" height="90" rx="10" fill="#FFFFFF" stroke="#1E2321" stroke-width="1.6" />
      <!-- Inner narrow-bezel glass display -->
      <rect x="54" y="27" width="132" height="78" rx="5.5" fill="#F8F9F6" stroke="#D5DAD3" stroke-width="1" />
      <!-- Landscape front camera dot -->
      <circle cx="120" cy="24" r="1.25" fill="#6E7571" />

      <!-- Multi-column Swiss tablet workspace wireframe -->
      <rect x="61" y="34" width="30" height="60" rx="3" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
      <rect x="66" y="40" width="14" height="2.8" rx="1.4" fill="#184232" />
      <line x1="66" y1="48" x2="85" y2="48" stroke="#D4D9D2" stroke-width="1.4" stroke-linecap="round" />
      <line x1="66" y1="54" x2="81" y2="54" stroke="#E5E7E3" stroke-width="1.4" stroke-linecap="round" />
      <line x1="66" y1="60" x2="84" y2="60" stroke="#E5E7E3" stroke-width="1.4" stroke-linecap="round" />
      <rect x="66" y="70" width="20" height="18" rx="2.5" fill="#F5F7F4" stroke="#DFE2DC" stroke-width="1" />

      <!-- Primary split canvas -->
      <rect x="96" y="34" width="52" height="60" rx="3" fill="#EDF4F0" stroke="#C5DBD0" stroke-width="1" />
      <line x1="103" y1="43" x2="132" y2="43" stroke="#184232" stroke-width="1.6" stroke-linecap="round" opacity="0.75" />
      <line x1="103" y1="50" x2="141" y2="50" stroke="#8EB0A0" stroke-width="1.3" stroke-linecap="round" />
      <path d="M104 78C112 68 122 82 132 70C136 65 139 67 141 69" stroke="#184232" stroke-width="1.3" stroke-linecap="round" opacity="0.65" />

      <!-- Right utility rail -->
      <rect x="153" y="34" width="26" height="27" rx="3" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
      <line x1="158" y1="43" x2="174" y2="43" stroke="#C9CEC7" stroke-width="1.3" stroke-linecap="round" />
      <line x1="158" y1="50" x2="170" y2="50" stroke="#DFE2DC" stroke-width="1.3" stroke-linecap="round" />
      <rect x="153" y="66" width="26" height="28" rx="3" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
      <circle cx="166" cy="80" r="6" stroke="#C5DBD0" stroke-width="1.2" fill="#EDF4F0" />

      <!-- Bottom home gesture bar -->
      <rect x="104" y="99.5" width="32" height="2" rx="1" fill="#9DA49F" />
    </svg>

    <!-- Laptop orthographic technical drawing (slim unibody lid + precision deck) -->
    <svg
      v-else
      class="device-svg device-svg-laptop"
      viewBox="0 0 240 132"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
    >
      <!-- Technical alignment crosshairs -->
      <line x1="18" y1="62" x2="28" y2="62" stroke="#C9CEC7" stroke-width="1" />
      <line x1="212" y1="62" x2="222" y2="62" stroke="#C9CEC7" stroke-width="1" />
      <line x1="28" y1="114" x2="212" y2="114" stroke="#DFE2DC" stroke-width="1" />

      <!-- Display Lid -->
      <rect x="46" y="18" width="148" height="84" rx="7" fill="#FFFFFF" stroke="#1E2321" stroke-width="1.6" />
      <!-- Screen Glass Area -->
      <rect x="52" y="24" width="136" height="72" rx="3" fill="#F8F9F6" stroke="#D5DAD3" stroke-width="1" />
      <!-- Webcam micro dot -->
      <circle cx="120" cy="21" r="1.2" fill="#6E7571" />

      <!-- Minimalist Swiss editorial screen grid -->
      <rect x="61" y="33" width="32" height="54" rx="2.5" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
      <rect x="66" y="39" width="16" height="2.6" rx="1.3" fill="#184232" />
      <line x1="66" y1="47" x2="86" y2="47" stroke="#D8DDD6" stroke-width="1.4" stroke-linecap="round" />
      <line x1="66" y1="53" x2="82" y2="53" stroke="#E5E7E3" stroke-width="1.4" stroke-linecap="round" />
      <line x1="66" y1="59" x2="85" y2="59" stroke="#E5E7E3" stroke-width="1.4" stroke-linecap="round" />

      <rect x="99" y="33" width="80" height="28" rx="2.5" fill="#EDF4F0" stroke="#C5DBD0" stroke-width="1" />
      <line x1="107" y1="43" x2="146" y2="43" stroke="#184232" stroke-width="1.6" stroke-linecap="round" opacity="0.7" />
      <line x1="107" y1="50" x2="165" y2="50" stroke="#8EB0A0" stroke-width="1.3" stroke-linecap="round" />

      <rect x="99" y="66" width="37" height="21" rx="2.5" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />
      <rect x="142" y="66" width="37" height="21" rx="2.5" fill="#FFFFFF" stroke="#E2E5DF" stroke-width="1" />

      <!-- Aluminum Deck Base -->
      <path
        d="M32 102H208L203 109.5C201.9 111.1 200.1 112 198.2 112H41.8C39.9 112 38.1 111.1 37 109.5L32 102Z"
        fill="#FFFFFF"
        stroke="#1E2321"
        stroke-width="1.6"
        stroke-linejoin="round"
      />
      <!-- Thumb opening notch -->
      <path d="M106 102H134V104.2C134 105.2 133.2 106 132.2 106H107.8C106.8 106 106 105.2 106 104.2V102Z" fill="#E5E7E3" />
      <!-- Subtle deck contour -->
      <line x1="44" y1="108.5" x2="196" y2="108.5" stroke="#E5E7E3" stroke-width="1" />
    </svg>

    <div v-if="specBadge" class="stage-meta-bottom">
      <span class="stage-spec-label">{{ specBadge }}</span>
    </div>
  </div>
</template>
