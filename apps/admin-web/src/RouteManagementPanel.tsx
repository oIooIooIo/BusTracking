import { useEffect, useMemo, useState } from 'react'
import { ArrowDownOutlined, ArrowLeftOutlined, ArrowUpOutlined, EditOutlined, PlusOutlined } from '@ant-design/icons'
import { Alert, Breadcrumb, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Space, Table, Tag, Typography, message } from 'antd'
import L from 'leaflet'
import { Circle, MapContainer, Marker, TileLayer, useMap, useMapEvents } from 'react-leaflet'
import { api, type Route, type RouteSummary, type Stop, type StopInput } from './api'

type Client = ReturnType<typeof api>
type Point = { latitude: number; longitude: number }
const HANOI: Point = { latitude: 21.0278, longitude: 105.8342 }
const markerIcon = L.divIcon({
  className: '',
  html: '<div style="width:18px;height:18px;border-radius:50%;background:#1677ff;border:3px solid white;box-shadow:0 1px 5px #333"></div>',
  iconSize: [18, 18], iconAnchor: [9, 9],
})

export default function RouteManagementPanel({ client, routes, reload }: { client: Client; routes: Route[]; reload: () => Promise<void> }) {
  const [showStops,setShowStops] = useState(false)
  const [editing,setEditing] = useState<Route | null | undefined>()
  if(showStops) return <StopCatalog client={client} onBack={()=>setShowStops(false)} onChanged={reload}/>
  return <Card title="Routes" extra={<Space><Button onClick={()=>setShowStops(true)}>Manage stops</Button>
    <Button icon={<PlusOutlined/>} onClick={()=>setEditing(null)}>Add route</Button></Space>}>
    <Table rowKey="id" dataSource={routes} columns={[
      {title:'Route code',dataIndex:'code'},{title:'Name',dataIndex:'name'},
      {title:'Stops',render:(_,r:Route)=>r.stops.map(s=>s.name).join(' → ')},
      {title:'Status',render:(_,r:Route)=>r.active?'Active':'Inactive'},
      {title:'Action',render:(_,r:Route)=><Button onClick={()=>setEditing(r)}>Edit</Button>},
    ]}/>
    {editing!==undefined && <RouteModal key={editing?.id ?? 'new'} route={editing} client={client} reload={reload} onClose={()=>setEditing(undefined)}/>}
  </Card>
}
function RouteModal({ route, client, onClose, reload }: { route: Route | null; client: Client; onClose: () => void; reload: () => Promise<void> }) {
  const [form] = Form.useForm()
  const [stops, setStops] = useState<Stop[]>(route?.stops ?? [])
  const [picker, setPicker] = useState(false)
  const [saving, setSaving] = useState(false)
  const move = (index: number, delta: number) => setStops(current => { const next = [...current]; const target = index + delta; if (target < 0 || target >= next.length) return current; [next[index], next[target]] = [next[target], next[index]]; return next })
  const save = async (values: { code: string; name: string; active: boolean }) => {
    setSaving(true)
    try {
      const input = { ...values, stopIds: stops.map(stop => stop.id) }
      if (route) await client.updateRoute(route.id, input); else await client.createRoute(input)
      await reload(); message.success(route ? 'Route updated' : 'Route added'); onClose()
    } catch (cause) { message.error(cause instanceof Error ? cause.message : 'Unable to save route') } finally { setSaving(false) }
  }
  const center = stops[0] ?? HANOI
  return <>
    <Modal width={850} open title={route ? 'Edit route' : 'Add route'} onCancel={onClose} onOk={() => form.submit()} confirmLoading={saving} destroyOnHidden>
      <Form form={form} layout="vertical" initialValues={route ?? { code: "", name: "", active: true }} onFinish={save}>
        <Space align="start"><Form.Item name="code" label="Route code" rules={[{ required: true }]}><Input /></Form.Item><Form.Item name="name" label="Route name" rules={[{ required: true }]}><Input /></Form.Item><Form.Item name="active" valuePropName="checked"><Checkbox>Active</Checkbox></Form.Item></Space>
        <Typography.Title level={5}>Stops</Typography.Title>
        <Table rowKey="id" size="small" pagination={false} dataSource={stops} columns={[
          { title: '#', render: (_, __, index) => index + 1 }, { title: 'Stop code', dataIndex: 'code' }, { title: 'Name', dataIndex: 'name' },
          { title: 'Status', render: (_, stop: Stop) => stop.active ? <Tag color="green">Active</Tag> : <Tag>Inactive</Tag> },
          { title: 'Order', render: (_, __, index) => <Space><Button size="small" icon={<ArrowUpOutlined />} disabled={!index} onClick={() => move(index, -1)} /><Button size="small" icon={<ArrowDownOutlined />} disabled={index === stops.length - 1} onClick={() => move(index, 1)} /></Space> },
          { title: 'Action', render: (_, stop: Stop) => <Button danger type="link" onClick={() => setStops(current => current.filter(item => item.id !== stop.id))}>Remove</Button> },
        ]} />
        <Button style={{ marginTop: 12 }} type="dashed" icon={<PlusOutlined />} onClick={() => setPicker(true)}>Add stop</Button>
      </Form>
    </Modal>
    <StopPicker open={picker} client={client} excluded={new Set(stops.map(stop => stop.id))} initialCenter={center} onClose={() => setPicker(false)} onSelect={stop => { setStops(current => [...current, stop]); setPicker(false) }} />
  </>
}

function StopPicker({ open, client, excluded, initialCenter, onClose, onSelect }: { open: boolean; client: Client; excluded: Set<string>; initialCenter: Point; onClose: () => void; onSelect: (stop: Stop) => void }) {
  const [query, setQuery] = useState('')
  const [rows, setRows] = useState<Stop[]>([])
  const [creating, setCreating] = useState(false)
  useEffect(() => { if (open) void client.stops(query, true).then(setRows).catch(cause => message.error(String(cause))) }, [open, query, client])
  const candidates = rows.filter(stop => !excluded.has(stop.id))
  return <>
    <Modal open={open} title="Add stop to route" footer={null} onCancel={onClose} width={760} destroyOnHidden>
      <Space direction="vertical" style={{ width: '100%' }}>
        <Input.Search allowClear placeholder="Search stop code or name" value={query} onChange={event => setQuery(event.target.value)} />
        <Table rowKey="id" size="small" dataSource={candidates} pagination={{ pageSize: 6 }} locale={{ emptyText: 'No matching active stops' }} columns={[
          { title: 'Stop code', dataIndex: 'code' }, { title: 'Name', dataIndex: 'name' },
          { title: 'Location', render: (_, stop: Stop) => `${stop.latitude.toFixed(6)}, ${stop.longitude.toFixed(6)}` },
          { title: 'Action', render: (_, stop: Stop) => <Button type="link" onClick={() => onSelect(stop)}>Add</Button> },
        ]} />
        <Button icon={<PlusOutlined />} onClick={() => setCreating(true)}>Create new stop</Button>
      </Space>
    </Modal>
    <StopEditor open={creating} client={client} stop={null} initialCenter={initialCenter} onClose={() => setCreating(false)} onSaved={stop => { setCreating(false); onSelect(stop) }} />
  </>
}

export function StopCatalog({ client, onBack, onChanged }: { client: Client; onBack?: () => void; onChanged: () => Promise<void> }) {
  const [query, setQuery] = useState('')
  const [rows, setRows] = useState<Stop[]>([])
  const [editing, setEditing] = useState<Stop | null | undefined>()
  const load = async () => setRows(await client.stops(query))
  useEffect(() => {
    let cancelled = false
    void client.stops(query).then(items => { if (!cancelled) setRows(items) }).catch(cause => message.error(String(cause)))
    return () => { cancelled = true }
  }, [client, query])
  return <Space direction="vertical" size="large" style={{ width: '100%' }}>
    {onBack && <Breadcrumb items={[{ title: <a onClick={onBack}>Routes</a> }, { title: 'Stops' }]} />}
    <Card title="Stops" extra={<Space>{onBack && <Button icon={<ArrowLeftOutlined />} onClick={onBack}>Back to routes</Button>}<Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing(null)}>Add stop</Button></Space>}>
      <Input.Search allowClear placeholder="Search stop code or name" value={query} onChange={event => setQuery(event.target.value)} style={{ maxWidth: 360, marginBottom: 16 }} />
      <Table rowKey="id" dataSource={rows} columns={[
        { title: 'Stop code', dataIndex: 'code' }, { title: 'Name', dataIndex: 'name' },
        { title: 'Location', render: (_, stop: Stop) => `${stop.latitude.toFixed(6)}, ${stop.longitude.toFixed(6)}` },
        { title: 'Radius', render: (_, stop: Stop) => `${stop.radiusMeters} m` }, { title: 'Routes', dataIndex: 'routeCount' },
        { title: 'Status', render: (_, stop: Stop) => stop.active ? <Tag color="green">Active</Tag> : <Tag>Inactive</Tag> },
        { title: 'Action', render: (_, stop: Stop) => <Button type="link" icon={<EditOutlined />} onClick={() => setEditing(stop)}>Edit</Button> },
      ]} />
    </Card>
    <StopEditor open={editing !== undefined} client={client} stop={editing ?? null} initialCenter={editing ?? HANOI} onClose={() => setEditing(undefined)} onSaved={async () => { setEditing(undefined); await load(); await onChanged() }} />
  </Space>
}

function StopEditor({ open, client, stop, initialCenter, onClose, onSaved }: { open: boolean; client: Client; stop: Stop | null; initialCenter: Point; onClose: () => void; onSaved: (stop: Stop) => void | Promise<void> }) {
  const [form] = Form.useForm<StopInput>()
  const [saving, setSaving] = useState(false)
  const [usedBy, setUsedBy] = useState<RouteSummary[]>([])
  const latitude = Form.useWatch('latitude', form) ?? initialCenter.latitude
  const longitude = Form.useWatch('longitude', form) ?? initialCenter.longitude
  const radiusMeters = Form.useWatch('radiusMeters', form) ?? 100
  useEffect(() => {
    if (!open) return
    form.setFieldsValue(stop ? { name: stop.name, latitude: stop.latitude, longitude: stop.longitude, radiusMeters: stop.radiusMeters, active: stop.active } : { name: '', latitude: initialCenter.latitude, longitude: initialCenter.longitude, radiusMeters: 100, active: true })
    void (stop?.routeCount ? client.stopRoutes(stop.id) : Promise.resolve([])).then(setUsedBy)
  }, [open, stop, initialCenter.latitude, initialCenter.longitude, form, client])
  const save = async (values: StopInput) => {
    setSaving(true)
    try {
      const saved = stop ? await client.updateStop(stop.id, values) : await client.createStop(values)
      message.success(stop ? 'Stop updated' : `Stop ${saved.code} created`); await onSaved(saved)
    } catch (cause) { message.error(cause instanceof Error ? cause.message : 'Unable to save stop') } finally { setSaving(false) }
  }
  return <Modal width={900} open={open} title={stop ? `Edit stop — ${stop.code}` : 'Add stop'} onCancel={onClose} onOk={() => form.submit()} confirmLoading={saving} destroyOnHidden>
    {usedBy.length > 0 && <Alert style={{ marginBottom: 16 }} type="warning" showIcon message="This is a shared stop" description={`Changes affect: ${usedBy.map(route => `${route.code} ${route.name}`).join(', ')}`} />}
    <Form form={form} layout="vertical" onFinish={save}>
      {stop && <Form.Item label="Stop code"><Input value={stop.code} readOnly /></Form.Item>}
      <Form.Item name="name" label="Stop name" rules={[{ required: true, whitespace: true }]}><Input /></Form.Item>
      <Space align="start" wrap>
        <Form.Item name="latitude" label="Latitude" rules={[{ required: true }]}><InputNumber min={-90} max={90} precision={6} style={{ width: 180 }} /></Form.Item>
        <Form.Item name="longitude" label="Longitude" rules={[{ required: true }]}><InputNumber min={-180} max={180} precision={6} style={{ width: 180 }} /></Form.Item>
        <Form.Item name="radiusMeters" label="Radius (m)" rules={[{ required: true }]}><InputNumber min={1} style={{ width: 140 }} /></Form.Item>
        <Form.Item name="active" valuePropName="checked"><Checkbox>Active</Checkbox></Form.Item>
      </Space>
      <Typography.Text type="secondary">Click the map or drag the marker to set the coordinates.</Typography.Text>
      <StopMap latitude={latitude} longitude={longitude} radiusMeters={radiusMeters} onChange={(lat, lng) => form.setFieldsValue({ latitude: lat, longitude: lng })} />
    </Form>
  </Modal>
}

function StopMap({ latitude, longitude, radiusMeters, onChange }: { latitude: number; longitude: number; radiusMeters: number; onChange: (latitude: number, longitude: number) => void }) {
  const position = useMemo<[number, number]>(() => [latitude, longitude], [latitude, longitude])
  return <MapContainer center={position} zoom={13} style={{ height: 360, width: '100%', marginTop: 10 }}>
    <TileLayer attribution='&copy; OpenStreetMap contributors' url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png" />
    <MapInteraction position={position} radiusMeters={radiusMeters} onChange={onChange} />
  </MapContainer>
}

function MapInteraction({ position, radiusMeters, onChange }: { position: [number, number]; radiusMeters: number; onChange: (latitude: number, longitude: number) => void }) {
  const map = useMap()
  useEffect(() => { map.setView(position, map.getZoom()) }, [map, position])
  useMapEvents({ click: event => onChange(event.latlng.lat, event.latlng.lng) })
  return <><Circle center={position} radius={radiusMeters} pathOptions={{ color: '#1677ff', fillOpacity: 0.12 }} /><Marker position={position} icon={markerIcon} draggable eventHandlers={{ dragend: event => { const point = event.target.getLatLng(); onChange(point.lat, point.lng) } }} /></>
}
