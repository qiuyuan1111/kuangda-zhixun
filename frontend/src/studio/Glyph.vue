<script setup lang="ts">
import {
  ArrowDown, ArrowRight, ArrowLeft, Right, Back, Calendar, Search, OfficeBuilding, User, Location,
  Refresh, Clock, Monitor, Document, Message, Tickets, CollectionTag, Grid, DataAnalysis, CircleCheck,
  Switch, Close, Star, StarFilled, Warning, Setting, Watch, Check, FullScreen, ZoomIn, ZoomOut, List,
  School, ChatDotSquare, View, Aim, Timer, Guide, Reading
} from '@element-plus/icons-vue'
const icons = { ArrowDown, ArrowRight, ArrowLeft, Right, Back, Calendar, Search, OfficeBuilding, User, Location,
  Refresh, Clock, Monitor, Document, Message, Tickets, CollectionTag, Grid, DataAnalysis, CircleCheck,
  Switch, Close, Star, StarFilled, Warning, Setting, Watch, Check, FullScreen, ZoomIn, ZoomOut, List,
  School, ChatDotSquare, View, Aim, Timer, Guide, Reading }
defineProps<{ name: keyof typeof icons; size?: number }>()
</script>
<template><el-icon :size="size || 18" aria-hidden="true"><component :is="icons[name]" /></el-icon></template>
