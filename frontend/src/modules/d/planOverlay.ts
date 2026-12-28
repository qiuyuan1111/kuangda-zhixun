export type MapPlanTone = 'primary' | 'backup' | 'a' | 'b' | 'adopted' | 'pending'

export interface MapPlanOverlay {
  id: string
  seatKeys: string[]
  mode: 'ACTIVE' | 'PENDING' | 'COMPARISON' | 'BACKUP'
  kindLabel: string
  label: string
  tone: MapPlanTone
  segments: string[][]
}
