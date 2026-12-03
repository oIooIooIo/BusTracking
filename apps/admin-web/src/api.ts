export type RouteSummary = { id: string; code: string; name: string }
export type Stop = { id: string; code: string; name: string; latitude: number; longitude: number; radiusMeters: number; active: boolean; routeCount: number; order?: number }
export type StopInput = { name: string; latitude: number; longitude: number; radiusMeters: number; active: boolean }
export type RegistrationOptions = { stops: Pick<Stop, 'id' | 'code' | 'name'>[]; departures: string[] }
export type Bus = { id: string; code: string; name: string; installedDeviceCode?: string; installedHardwareSerial?: string; active: boolean; permissionVersion: number; routes: RouteSummary[]; desiredConfigurationVersion: number; appliedConfigurationVersion?: number; configurationSynced: boolean; configurationAppliedAt?: string }
export type Employee = { id: string; employeeNo: string; name: string; department: string; cardSn: string; active: boolean }
export type Device = { id: string; deviceCode: string; hardwareSerial: string; busId?: string; busCode?: string; active: boolean; lastSeenAt?: string }
export type DeviceAssignment = { id: string; deviceId: string; busId: string; busCode: string; busName: string; installedAt: string; removedAt?: string }
export type RoutePoint = { recordedAt: string; latitude: number; longitude: number; accuracyMeters?: number }
export type RouteHistory = { busId: string; from: string; to: string; dailyMileageKm: number; points: RoutePoint[] }
export type BoardingEvent = { id: string; employeeId?: string; employeeNo?: string; employeeName?: string; employeeDepartment?: string; cardSn: string; result: string; eventType: string; scannedAt: string; permissionVersion?: number; busId: string; deviceId: string; routes: RouteSummary[]; stopId?: string; stopName?: string; latitude?: number; longitude?: number; locationRecordedAt?: string; locationSource: string; accuracyMeters?: number }

type Credentials = { username: string; password: string }
const baseUrl = import.meta.env.VITE_API_URL ?? 'http://localhost:8080/api/admin/v1'
const registrationBaseUrl = baseUrl.replace(/\/admin\/v1\/?$/, '/v1')

export function api(credentials: Credentials) {
  const request = async <T>(path: string, init?: RequestInit, apiBaseUrl = baseUrl): Promise<T> => {
    const headers = new Headers(init?.headers)
    headers.set('Authorization', `Basic ${btoa(`${credentials.username}:${credentials.password}`)}`)
    if (!(init?.body instanceof FormData) && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json')
    const response = await fetch(`${apiBaseUrl}${path}`, {
      ...init,
      headers,
    })
    if (!response.ok) {
      const body = await response.json().catch(() => ({ message: response.statusText }))
      throw new Error(body.message ?? `Request failed: ${response.status}`)
    }
    if (response.status === 204) return undefined as T
    return response.json() as Promise<T>
  }
  return {
    registrationOptions: () => request<RegistrationOptions>('/registrations/options', undefined, registrationBaseUrl),
    planning: async <T>(path: string, method = 'GET', body?: unknown): Promise<T> => {
      const headers = { Authorization: `Basic ${btoa(`${credentials.username}:${credentials.password}`)}`, 'Content-Type': 'application/json' }
      const response = await fetch(baseUrl + '/planning/' + path, { method, headers, body: JSON.stringify(body) })
      if (!response.ok) throw new Error((await response.json()).message ?? response.statusText)
      const text = await response.text()
      return text ? JSON.parse(text) as T : undefined as T
    },
    buses: () => request<Bus[]>('/buses'),
    stops: (q?: string, active?: boolean) => {
      const params = new URLSearchParams()
      if (q) params.set('q', q)
      if (active !== undefined) params.set('active', String(active))
      return request<Stop[]>(`/stops?${params}`)
    },
    createStop: (input: StopInput) => request<Stop>('/stops', { method: 'POST', body: JSON.stringify(input) }),
    updateStop: (id: string, input: StopInput) => request<Stop>('/stops/' + id, { method: 'PUT', body: JSON.stringify(input) }),
    createBus: (input: { code: string; name: string; active: boolean }) => request<Bus>('/buses', { method: 'POST', body: JSON.stringify(input) }),
    updateBus: (id: string, input: { code: string; name: string; active: boolean }) => request<Bus>(`/buses/${id}`, { method: 'PUT', body: JSON.stringify(input) }),
    devices: () => request<Device[]>('/devices'),
    createDevice: (input: Omit<Device, 'id' | 'deviceCode' | 'busCode' | 'lastSeenAt'>) => request<Device>('/devices', { method: 'POST', body: JSON.stringify(input) }),
    updateDevice: (id: string, input: Omit<Device, 'id' | 'deviceCode' | 'busCode' | 'lastSeenAt'>) => request<Device>(`/devices/${id}`, { method: 'PUT', body: JSON.stringify(input) }),
    assignmentHistory: (id: string) => request<DeviceAssignment[]>(`/devices/${id}/assignment-history`),
    employees: (employeeNo?: string) => request<Employee[]>(`/employees${employeeNo ? `?employeeNo=${encodeURIComponent(employeeNo)}` : ''}`),
    createEmployee: (input: Omit<Employee, 'id'>) => request<Employee>('/employees', { method: 'POST', body: JSON.stringify(input) }),
    updateEmployee: (id: string, input: Omit<Employee, 'id'>) => request<Employee>(`/employees/${id}`, { method: 'PUT', body: JSON.stringify(input) }),
    route: (busId: string, from: string, to: string) => request<RouteHistory>(`/buses/${busId}/gps-points?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`),
    events: (busId: string, from: string, to: string) => request<BoardingEvent[]>(`/buses/${busId}/boarding-events?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`),
  }
}
