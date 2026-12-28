/** Approved declarations belong to one unit and one revision. */
export const petOptions = {
  CAT_ALLOWED: '允许养猫',
  NO_CATS: '不允许养猫',
  NO_PETS: '不允许养宠物',
} as const

export const features = [
  { key: 'desk', name: '书桌', yes: '配有书桌', no: '无书桌' },
  { key: 'balcony', name: '阳台', yes: '有阳台', no: '无阳台' },
  { key: 'lift', name: '电梯', yes: '有电梯', no: '无电梯' },
  { key: 'metro', name: '近地铁', yes: '近地铁', no: '离地铁较远' },
  { key: 'green', name: '周边绿地', yes: '附近有绿地', no: '附近无绿地' },
  { key: 'light', name: '采光较好', yes: '采光较好', no: '采光一般' },
  { key: 'quiet', name: '环境安静', yes: '环境安静', no: '环境不安静' },
] as const

type Feature = (typeof features)[number]['key']
export type RentalAttributes = {
  rooms?: number | null
  halls?: number | null
  petPolicy?: keyof typeof petOptions | null
} & Partial<Record<Feature, boolean | null>>

export function editableAttributes(saved?: RentalAttributes | null) {
  return {
    rooms: saved?.rooms ?? null,
    halls: saved?.halls ?? null,
    petPolicy: saved?.petPolicy ?? null,
    ...Object.fromEntries(features.map(({ key }) => [key, saved?.[key] ?? null])),
  } as Required<RentalAttributes>
}

export function compactAttributes(input: RentalAttributes): RentalAttributes | undefined {
  const values = Object.entries(editableAttributes(input)).filter(([, value]) => value != null)
  return values.length ? Object.fromEntries(values) : undefined
}

export function attributeLabels(input?: RentalAttributes | null): string[] {
  if (!input) return []
  const labels: string[] = []
  const layout = (input.rooms == null ? '' : input.rooms + '室') + (input.halls == null ? '' : input.halls + '厅')
  if (layout) labels.push(layout)
  if (input.petPolicy && Object.hasOwn(petOptions, input.petPolicy)) labels.push(petOptions[input.petPolicy])
  for (const { key, yes, no } of features) {
    if (input[key] === true) labels.push(yes)
    if (input[key] === false) labels.push(no)
  }
  return labels
}
