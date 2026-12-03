import { useEffect, useState } from 'react'
import { Alert, Button, Card, Form, Input, Modal, Popconfirm, Spin, Select, Space, Table, Tabs, Tag } from 'antd'
import dayjs from 'dayjs'
import { api, type Employee, type Bus, type Stop, type RegistrationOptions } from './api'

type Row = Record<string, string>
type ShiftDetails = {
  id: string; name: string; direction: string; valid_from: string; valid_until: string;
  departure: string; starts_at: string; ends_at: string; stopIds: string[]; busIds: string[]
}
type Option = { label: string; value: string }
type Props = { client: ReturnType<typeof api>; employees: Employee[]; buses: Bus[] }
const required = [{ required: true }]
function field(name: string, label: string, options: Option[], multiple = false, mandatory = true) {
  return <Form.Item name={name} label={label} rules={mandatory ? required : undefined}>
    <Select showSearch optionFilterProp="label" mode={multiple ? 'multiple' : undefined} options={options} />
  </Form.Item>
}
function input(name: string, label: string, type = 'text') {
  return <Form.Item name={name} label={label} rules={required}><Input type={type} /></Form.Item>
}
function table(rows: Row[], columns: [string, string][]) {
  return <Table size="small" dataSource={rows.map((r,i) => ({...r,key:i}))}
    columns={columns.map(([dataIndex,title]) => ({dataIndex,title}))} />
}
const submit = <Button htmlType="submit" type="primary">Save</Button>

export default function PlanningPanel({ client, employees, buses }: Props) {
  const [date,setDate] = useState(dayjs().format('YYYY-MM-DD'))
  const [revision,refresh] = useState(0)
  const [error,setError] = useState('')
  const [status,setStatus] = useState('')
  const [data,setData] = useState<{ stops: Stop[]; times: {departure:string;active:boolean}[];
    pickups: Row[]; registrations: Row[]; shifts: Row[] }>()
  const [registrationChoices, setRegistrationChoices] = useState<{ options?: RegistrationOptions; error?: string }>({})
  const [shift] = Form.useForm()
  const selectedStopIds = Form.useWatch('stopIds',shift) as string[] | undefined
  const selectedDeparture = Form.useWatch('departure',shift) as string | undefined
  const [assignedStops,setAssignedStops] = useState<{stop_id:string;stop_name:string}[]>([])
  const [editingShiftId,setEditingShiftId] = useState<string>()
  const [loadingShift,setLoadingShift] = useState(false)
  const [pickup] = Form.useForm()
  const [timeForm] = Form.useForm()
  const [pickupId,setPickupId] = useState('')
  const [original,setOriginal] = useState('')
  const [roster,setRoster] = useState<Row[]>([])
  const [rosterId,setRosterId] = useState<string>()
  const [rosterLoading,setRosterLoading] = useState(false)
  const [rosterError,setRosterError] = useState('')
  const [pickupSearch,setPickupSearch] = useState('')
  const [pickupStopFilter,setPickupStopFilter] = useState<string>()
  const [pickupStatusFilter,setPickupStatusFilter] = useState<string>()
  const [pickupPage,setPickupPage] = useState(1)
  useEffect(()=>{
    // Ignore an old request when the dialog closes or another shift/date is selected.
    let current=true
    if(!rosterId) return
    setRosterLoading(true)
    setRosterError('')
    Promise.all([client.planning<Row[]>('shifts/'+rosterId+'/passengers?date='+date),client.planning<{stop_id:string;stop_name:string}[]>('shifts/'+rosterId+'/stops')])
      .then(([rows,stops])=>{if(current){setRoster(rows);setAssignedStops(stops)}})
      .catch(e=>{if(current)setRosterError(String(e))})
      .finally(()=>{if(current)setRosterLoading(false)})
    return ()=>{current=false}
  },[client,date,revision,rosterId])
  useEffect(() => {
    let current = true
    const read = <T,>(path: string) => client.planning<T>(path)
    Promise.all([client.stops(undefined,true),
      read<{departure:string;active:boolean}[]>('options')] as const)
      .then(async ([stops,times]) => {
        const [pickups,registrations,shifts] = await Promise.all(
          ['pickups','registrations','shifts'].map(path => read<Row[]>(path+'?date='+date)))
        if (current) setData({stops,times,pickups,registrations,shifts})
      }).catch(e => { if (current) setError(String(e)) })
    return () => { current = false }
  },[client,date,revision])
  useEffect(() => {
    let current = true
    client.registrationOptions()
      .then(options => { if (current) setRegistrationChoices({ options }) })
      .catch(err => { if (current) setRegistrationChoices({ error: String(err) }) })
    return () => { current = false }
  }, [client, revision])
  async function save(path:string,method:string,body:unknown) {
    try {
      await client.planning(path,method,body)
      setError(''); setStatus('Saved'); refresh(v=>v+1)
      return true
    } catch(e) { setError(String(e)); setStatus(''); return false }
  }
  async function editShift(id:string) {
    setLoadingShift(true)
    try {
      const details=await client.planning<ShiftDetails>('shifts/'+id+'?date='+date)
      shift.resetFields()
      shift.setFieldsValue({name:details.name,direction:details.direction,start:date,end:details.valid_until,
        departure:details.departure.slice(0,5),startsAt:details.starts_at.slice(0,5),
        endsAt:details.ends_at.slice(0,5),stopIds:details.stopIds,busIds:details.busIds})
      setEditingShiftId(id)
      setStatus('Editing from '+date+'. Earlier records are retained. Existing passenger memberships carry forward.')
      setError('')
    } catch(e){setError(String(e))}
    finally{setLoadingShift(false)}
  }
  if (!data) return <Card>{error || 'Loading ride planning…'}</Card>
  const stopOptions = data.stops.map(s=>({value:s.id,label:s.name+' · '+s.code}))
  const homeStops = stopOptions
  const staff = employees.filter(e=>e.active).map(e=>({value:e.id,label:e.employeeNo+' · '+e.name}))
  const registrationStops = (registrationChoices.options?.stops ?? []).map(stop => ({
    value: stop.id, label: `${stop.name} · ${stop.code}`,
  }))
  const registrationTimes = (registrationChoices.options?.departures ?? []).map(departure => ({
    value: departure, label: departure.slice(0, 5),
  }))
  const groups = new Map<string,Row[]>()
  for (const row of data.registrations) {
    const key = [row.departure,row.origin_id,row.destination_id].join('/')
    groups.set(key,[...(groups.get(key) ?? []),row])
  }
  const demand = [...groups].map(([value,rows])=>({value,label:rows[0].departure+' · '+rows[0].origin_name+' → '+rows[0].destination_name+
    ' · '+rows.length+' registered / '+rows.filter(r=>!r.shift_id).length+' unassigned'}))
  const matchesStops = (row:Row, ids:string[]) => ids.indexOf(row.origin_id)>=0 && ids.indexOf(row.destination_id)>ids.indexOf(row.origin_id)
  const groupOptions = (ids:string[],departure?:string) => demand.filter(group=>{
    const row=groups.get(group.value)![0]
    return row.departure.slice(0,5)===departure?.slice(0,5) && matchesStops(row,ids)
  })
  const currentShift=data.shifts.find(row=>row.id===rosterId)
  const pickupFilterOptions=[...new Map(data.pickups.map(row=>[row.stop_id,row.stop_name])).entries()]
    .map(([value,label])=>({value,label})).sort((a,b)=>a.label.localeCompare(b.label))
  const query=pickupSearch.trim().toLocaleLowerCase()
  // Filters share one result set so search, accommodation and status combine with AND.
  const filteredPickups=data.pickups.filter(row=>{
    const text=[row.employee_no,row.name,row.stop_name].join(' ').toLocaleLowerCase()
    const matchesStatus=!pickupStatusFilter || (pickupStatusFilter==='ended' ? !!row.ended_at : !row.ended_at)
    return text.includes(query) && (!pickupStopFilter || row.stop_id===pickupStopFilter) && matchesStatus
  })
  const closeRoster=()=>{
    setRosterId(undefined)
    setRoster([])
    setAssignedStops([])
    setRosterError('')
    setRosterLoading(false)
  }
  return <Card><Space wrap><label>Operating date <Input type="date" value={date} onChange={e=>{
    if(e.target.value){ setDate(e.target.value); setData(undefined); setRosterId(undefined); setRoster([]); setEditingShiftId(undefined); shift.resetFields(); pickup.resetFields(); setPickupId('');setPickupPage(1) }
  }}/></label><Button onClick={()=>refresh(v=>v+1)}>Refresh</Button>{status && <Tag>{status}</Tag>}</Space>
    {error && <Alert type="error" message={error} closable onClose={()=>setError('')}/>}
    <Tabs items={[
      {key:'dispatch',label:'Dispatch',children:<>
        <Table rowKey="id" dataSource={data.shifts} columns={[
          ...[['name','Shift'],['direction','Trip type'],['departure','Departure'],['itinerary','Stops'],
            ['buses','Buses'],['passengers','Passengers']].map(([dataIndex,title])=>({dataIndex,title})),
          {title:'Actions',render:(_,row)=><Button loading={loadingShift} onClick={()=>editShift(row.id)}>Edit</Button>},
        ]}/>        <Select placeholder="View a shift roster" allowClear style={{width:320}} value={rosterId}
          options={data.shifts.map(r=>({value:r.id,label:r.name}))} onChange={id=>{setRosterId(id);setRoster([]);setAssignedStops([])}}/>
        <Modal key={rosterId ?? 'closed'} open={!!rosterId} title={currentShift ? currentShift.name+' · '+date : 'Shift roster'}
          width={1000} onCancel={closeRoster} footer={<Button onClick={closeRoster}>Close</Button>}
          destroyOnHidden styles={{body:{maxHeight:'70vh',overflowY:'auto'}}}>
          {rosterError && <Alert type="error" message={rosterError} showIcon/>}
          {error && <Alert type="error" message={error} showIcon/>}
          {status && <Tag>{status}</Tag>}
          <Spin spinning={rosterLoading}>
          <Space wrap style={{marginBottom:12}}>
            <span>Departure {currentShift?.departure?.slice(0,5)}</span>
            <span>Buses {currentShift?.buses}</span>
            <span>{roster.length} passengers</span>
          </Space>
          <p>{assignedStops.map(stop=>stop.stop_name).join(' → ')}</p>
          <Button onClick={()=>{
            if(!currentShift)return
            setEditingShiftId(undefined)
            shift.resetFields()
            shift.setFieldsValue({name:currentShift.name,direction:currentShift.direction,start:date,end:date,
              departure:currentShift.departure.slice(0,5),startsAt:currentShift.starts_at.slice(0,5),
              endsAt:currentShift.ends_at.slice(0,5),stopIds:assignedStops.map(s=>s.stop_id)})
            setStatus('Copied stop sequence and times. Select buses and passengers, then save as a new shift.')
            closeRoster()
            requestAnimationFrame(()=>document.getElementById('shift-editor')?.scrollIntoView({behavior:'smooth',block:'start'}))
          }} disabled={rosterLoading || !!rosterError}>Copy as new shift</Button>
          <Form name="roster-batch" disabled={rosterLoading || !!rosterError} layout="vertical" onFinish={v=>save('shifts/'+rosterId+'/passengers/batch','POST',{
            date,pickupStops:v.pickupStops ?? [],registrationIds:(v.groups ?? []).flatMap((key:string)=>
              (groups.get(key) ?? []).filter(r=>!r.shift_id).map(r=>r.id)),
          })}>
            {field('pickupStops','Add residents by accommodation',homeStops.filter(s=>assignedStops.some(stop=>stop.stop_id===s.value)),true,false)}
            {field('groups','Add registrations by hotel and time',groupOptions(assignedStops.map(s=>s.stop_id),currentShift?.departure),true,false)}
            <Button type="primary" htmlType="submit">Add matching passengers</Button>
          </Form>
          {table(roster,[['employee_no','Employee no.'],['name','Name'],['source','Source'],['valid_until','Through']])}
          <Form name="roster-members" disabled={rosterLoading || !!rosterError} layout="inline" onFinish={v=>save('shifts/'+rosterId+'/passengers','PUT',
            {start:date,employeeIds:v.employeeIds,include:v.action==='add'})}>
            {field('employeeIds','Passengers',staff,true)}
            {field('action','Change from selected date',[{value:'add',label:'Add'},{value:'remove',label:'Remove'}])}{submit}
          </Form>
          </Spin>
        </Modal>
        {editingShiftId && <Space><Tag>Editing shift</Tag><Button onClick={()=>{
          setEditingShiftId(undefined);shift.resetFields();setStatus('')
        }}>Cancel edit</Button></Space>}
        <Form name="shift" id="shift-editor" form={shift} layout="vertical" onValuesChange={changed=>{
            if (changed.stopIds || changed.departure) {
              shift.setFieldsValue({pickupStops:[],groups:[]})
            }
            if (!changed.departure) return
            const [hours,minutes]=changed.departure.split(':').map(Number)
            const departure=dayjs().startOf('day').add(hours,'hour').add(minutes,'minute')
            shift.setFieldsValue({
              startsAt:departure.subtract(10,'minute').format('HH:mm'),
              endsAt:departure.add(50,'minute').format('HH:mm'),
            })
          }} initialValues={{start:date,end:date,direction:'OUTBOUND'}}
          onFinish={async v=>{
            const registrationIds=(v.groups ?? []).flatMap((g:string)=>(groups.get(g) ?? []).filter(r=>!r.shift_id).map(r=>r.id))
            const details={name:v.name,stopIds:v.stopIds,direction:v.direction,start:v.start,end:v.end,
              departure:v.departure,startsAt:v.startsAt,endsAt:v.endsAt,busIds:v.busIds,
              employeeIds:editingShiftId?[]:(v.employeeIds ?? []),
              pickupStops:editingShiftId?[]:(v.pickupStops ?? []),registrationIds:editingShiftId?[]:registrationIds}
            const saved=await save(editingShiftId?'shifts/'+editingShiftId:'shifts',editingShiftId?'PUT':'POST',
              editingShiftId?{effectiveFrom:v.start,details}:details)
            if(saved){shift.resetFields();setEditingShiftId(undefined);setRosterId(undefined);setRoster([]);setAssignedStops([])}          }}>
          {input('name','Shift name')}{field('direction','Trip type',[{label:'To work',value:'INBOUND'},{label:'From work',value:'OUTBOUND'}])}
          <Form.List name="stopIds" rules={[{validator:async(_,values)=>{
            if(!values || values.length<2) throw new Error('Select at least two stops')
            if(new Set(values).size!==values.length) throw new Error('Select each stop only once')
          }}]}>
            {(fields,{add,remove,move},{errors})=><>
              {fields.map((item,index)=><div key={item.key}><Space align="baseline">
                <Form.Item name={item.name} label={index===0?'First stop':'Next stop'} rules={required}>
                  <Select showSearch optionFilterProp="label" style={{width:300}}
                    options={stopOptions.filter(option=>option.value===selectedStopIds?.[index] || !selectedStopIds?.includes(option.value))}/>
                </Form.Item>
                <Button disabled={index===0} onClick={()=>move(index,index-1)}>↑</Button>
                <Button disabled={index===fields.length-1} onClick={()=>move(index,index+1)}>↓</Button>
                <Button onClick={()=>remove(item.name)}>Remove</Button>
              </Space></div>)}
              <Button onClick={()=>add()}>Add stop</Button>
              <Form.ErrorList errors={errors}/>
            </>}
          </Form.List>
          {field('busIds','Buses sharing this roster',buses.filter(b=>b.active).map(b=>({value:b.id,label:b.code})),true)}
          <Space wrap>{input('start',editingShiftId?'Changes effective from':'Valid from','date')}{input('end','Valid through','date')}{input('departure','Departure','time')}
          {input('startsAt','Scanning from','time')}{input('endsAt','Scanning until','time')}</Space>

          {!editingShiftId && <>
          {field('employeeIds','Passengers',staff,true,false)}
          {field('pickupStops','Include residents by accommodation',homeStops.filter(s=>selectedStopIds?.includes(s.value)),true,false)}
          {field('groups','Include unassigned registrations',groupOptions(selectedStopIds ?? [],selectedDeparture),true,false)}
          </>}
          <Button type="primary" htmlType="submit">{editingShiftId?'Save changes':'Save'}</Button>
        </Form></>},
      {key:'registration',label:'Daily registrations',children:<>
        {demand.map(group=><p key={group.value}>{group.label}</p>)}
        {table(data.registrations,[['employee_no','Employee no.'],['employee_name','Name'],['department','Department'],['project','Project'],['origin_name','From'],['destination_name','To'],['departure','Departure']])}
        {registrationChoices.options
          ? <Form layout="vertical" onFinish={v=>save('registrations/'+date,'PUT',v)}>
              {field('employeeId','Employee',staff)}{input('project','Project')}
              {field('origin','Boarding stop',registrationStops)}{field('destination','Destination',registrationStops)}
              {field('departure','Departure',registrationTimes)}{submit}
            </Form>
          : registrationChoices.error
            ? <Alert type="error" message="Could not load registration options" description={registrationChoices.error} />
            : <Spin />
        }</>},
      {key:'pickup',label:'Accommodation',children:<>
        {homeStops.map(s=>{const count=data.pickups.filter(r=>r.stop_id===s.value && !r.ended_at).length
          return count ? <Tag key={s.value}>{s.label} · {count}</Tag> : null})}
        <Space wrap style={{marginBottom:16}}>
          <Input.Search allowClear placeholder="Employee no., name or accommodation"
            aria-label="Search accommodation records" style={{width:320}} value={pickupSearch}
            onChange={event=>{setPickupSearch(event.target.value);setPickupPage(1)}}/>
          <Select allowClear showSearch optionFilterProp="label" placeholder="All accommodations"
            aria-label="Filter accommodation" style={{width:260}} value={pickupStopFilter}
            options={pickupFilterOptions} onChange={value=>{setPickupStopFilter(value);setPickupPage(1)}}/>
          <Select allowClear placeholder="All statuses" aria-label="Filter accommodation status"
            style={{width:160}} value={pickupStatusFilter}
            options={[{value:'active',label:'Active'},{value:'ended',label:'Ended'}]}
            onChange={value=>{setPickupStatusFilter(value);setPickupPage(1)}}/>
          <Button onClick={()=>{setPickupSearch('');setPickupStopFilter(undefined);setPickupStatusFilter(undefined);setPickupPage(1)}}>Clear filters</Button>
        </Space>
        <Table rowKey="id" dataSource={filteredPickups}
          pagination={{current:Math.min(pickupPage,Math.max(1,Math.ceil(filteredPickups.length/10))),pageSize:10,showSizeChanger:false,
            onChange:setPickupPage,showTotal:total=>total+' records'}} columns={[
          {title:'Employee no.',dataIndex:'employee_no'},{title:'Name',dataIndex:'name'},
          {title:'Stop',dataIndex:'stop_name'},{title:'From',dataIndex:'valid_from'},
          {title:'Through',dataIndex:'valid_until'},
          {title:'Status',render:(_,row)=>row.ended_at ? 'Ended' : 'Active'},
          {title:'Actions',render:(_,row)=><Space>
            <Button disabled={!!row.ended_at} onClick={()=>{
              setPickupId(row.id)
              pickup.setFieldsValue({employeeId:row.employee_id,stopId:row.stop_id,start:row.valid_from,end:row.valid_until})
            }}>Edit</Button>
            <Popconfirm title="End this pickup eligibility now?" description="Updated eligibility takes effect on the tablet after its next sync."
              onConfirm={()=>save('pickups/'+row.id+'/end','POST',{})}>
              <Button danger disabled={!!row.ended_at}>End now</Button>
            </Popconfirm>
          </Space>}
        ]}/>
        {pickupId && <Space><Tag>Editing pickup record</Tag><Button onClick={()=>{setPickupId('');pickup.resetFields()}}>Cancel edit</Button></Space>}        <Form form={pickup} layout="vertical" initialValues={{start:date}} onFinish={async v=>{
          if(await save(pickupId ? 'pickups/'+pickupId : 'pickups',pickupId ? 'PUT' : 'POST',v)){pickup.resetFields();setPickupId('')}
        }}>{field('employeeId','Employee',staff)}{field('stopId','Pickup stop',homeStops)}
          {input('start','Valid from','date')}{input('end','Valid through','date')}{submit}</Form></>},
      {key:'catalog',label:'Departure times',children:<>
        <Select placeholder="Choose a time to edit" allowClear style={{width:220}} value={original || undefined}
          options={data.times.map(t=>({value:t.departure,label:t.departure+(t.active?'':' (inactive)')}))}
          onChange={v=>{setOriginal(v ?? '');timeForm.setFieldsValue({departure:v?.slice(0,5),active:data.times.find(t=>t.departure===v)?.active===false?'no':'yes'})}}/>
        <Form form={timeForm} layout="vertical" initialValues={{active:'yes'}} onFinish={async v=>{
          if(await save('options/'+(original || v.departure),'PUT',{departure:v.departure,active:v.active==='yes'})){timeForm.resetFields();setOriginal('')}
        }}>{input('departure','Departure time','time')}{field('active','Available to employees',[{value:'yes',label:'Yes'},{value:'no',label:'No'}])}{submit}</Form></>},
    ]}/></Card>
}
