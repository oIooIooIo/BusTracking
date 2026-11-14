import { useEffect, useMemo, useState } from 'react'
import { EditOutlined, PlusOutlined } from '@ant-design/icons'
import { Button, Card, Checkbox, Form, Input, InputNumber, Modal, Space, Table, Tag, Typography, message } from 'antd'
import L from 'leaflet'
import { Circle, MapContainer, Marker, TileLayer, useMap, useMapEvents } from 'react-leaflet'
import { api, type Stop, type StopInput } from './api'

type Client = ReturnType<typeof api>
type Point = { latitude: number; longitude: number }
const HANOI: Point = { latitude: 21.0278, longitude: 105.8342 }
const markerIcon = L.divIcon({
  className: '',
  html: '<div style="width:18px;height:18px;border-radius:50%;background:#1677ff;border:3px solid white;box-shadow:0 1px 5px #333"></div>',
  iconSize: [18, 18], iconAnchor: [9, 9],
})

export function StopCatalog({ client, onChanged }: { client: Client; onChanged: () => Promise<void> }) {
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

    <Card title="Stops" extra={<Space><Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing(null)}>Add stop</Button></Space>}>
      <Input.Search allowClear placeholder="Search stop code or name" value={query} onChange={event => setQuery(event.target.value)} style={{ maxWidth: 360, marginBottom: 16 }} />
      <Table rowKey="id" dataSource={rows} columns={[
        { title: 'Stop code', dataIndex: 'code' }, { title: 'Name', dataIndex: 'name' },
        { title: 'Location', render: (_, stop: Stop) => `${stop.latitude.toFixed(6)}, ${stop.longitude.toFixed(6)}` },
        { title: 'Radius', render: (_, stop: Stop) => `${stop.radiusMeters} m` },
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

  const latitude = Form.useWatch('latitude', form) ?? initialCenter.latitude
  const longitude = Form.useWatch('longitude', form) ?? initialCenter.longitude
  const radiusMeters = Form.useWatch('radiusMeters', form) ?? 100
  useEffect(() => {
    if (!open) return
    form.setFieldsValue(stop ? { name: stop.name, latitude: stop.latitude, longitude: stop.longitude, radiusMeters: stop.radiusMeters, active: stop.active } : { name: '', latitude: initialCenter.latitude, longitude: initialCenter.longitude, radiusMeters: 100, active: true })

  }, [open, stop, initialCenter.latitude, initialCenter.longitude, form, client])
  const save = async (values: StopInput) => {
    setSaving(true)
    try {
      const saved = stop ? await client.updateStop(stop.id, values) : await client.createStop(values)
      message.success(stop ? 'Stop updated' : `Stop ${saved.code} created`); await onSaved(saved)
    } catch (cause) { message.error(cause instanceof Error ? cause.message : 'Unable to save stop') } finally { setSaving(false) }
  }
  return <Modal width={900} open={open} title={stop ? `Edit stop — ${stop.code}` : 'Add stop'} onCancel={onClose} onOk={() => form.submit()} confirmLoading={saving} destroyOnHidden>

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
