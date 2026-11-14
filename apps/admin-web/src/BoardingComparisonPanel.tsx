import {useEffect,useState} from 'react'
import {Alert,Button,Card,Input,Space,Table} from 'antd'
import dayjs from 'dayjs'
import {api} from './api'

export default function BoardingComparisonPanel({client}:{client:ReturnType<typeof api>}) {
  const [date,setDate]=useState(dayjs().format('YYYY-MM-DD'))
  const [revision,refresh]=useState(0)
  const [rows,setRows]=useState<Record<string,string>[]>([])
  const [error,setError]=useState('')
  const [loading,setLoading]=useState(false)
  useEffect(()=>{
    let current=true
    setLoading(true)
    client.planning<Record<string,string>[]>('reconciliation?date='+date)
      .then(data=>{if(current){setRows(data);setError('')}})
      .catch(e=>{if(current){setRows([]);setError(String(e))}})
      .finally(()=>{if(current)setLoading(false)})
    return ()=>{current=false}
  },[client,date,revision])
  return <Card><Space><Input type="date" value={date} onChange={e=>{if(e.target.value)setDate(e.target.value)}}/>
    <Button onClick={()=>refresh(n=>n+1)}>Refresh</Button></Space>
    {error && <Alert type="error" message={error}/>}
    <Table loading={loading} rowKey={(_,index)=>String(index)} dataSource={rows} columns={
      [['employee_no','Employee no.'],['name','Name'],['expected','Registered'],['actual','Actual'],
        ['bus','Bus'],['scanned_at','Scan time'],['comparison','Result']].map(([dataIndex,title])=>({dataIndex,title}))}/>
  </Card>
}
