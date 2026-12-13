"""PID-based memory and CPU counters without Python packages."""

import ctypes
import os
from pathlib import Path


class LinuxMetrics:
    def __init__(self, pid):
        self.proc = Path('/proc') / str(pid)
        self.hz = os.sysconf('SC_CLK_TCK')

    def sample(self):
        stat = (self.proc / 'stat').read_text().rsplit(')', 1)[1].split()
        memory = read_kib(self.proc / 'status')
        system = read_kib(Path('/proc/meminfo'))
        with Path('/proc/stat').open() as counters:
            cpu = [int(value) for value in counters.readline().split()[1:9]]
        idle = cpu[3] + cpu[4]
        rss = memory['VmRSS']
        anonymous = memory.get('RssAnon')
        file_backed = memory.get('RssFile')
        shmem = memory.get('RssShmem')
        return {
            'user_cpu_s': int(stat[11]) / self.hz,
            'kernel_cpu_s': int(stat[12]) / self.hz,
            'threads': int(stat[17]),
            'rss_bytes': rss,
            'rss_peak_bytes': memory.get('VmHWM'),
            'private_bytes': None,
            'private_rss_bytes': None,
            'process_commit_bytes': None,
            'process_peak_commit_bytes': None,
            'virtual_size_bytes': memory.get('VmSize'),
            'anonymous_rss_bytes': anonymous,
            'file_rss_bytes': file_backed,
            'shmem_rss_bytes': shmem,
            'system_commit_bytes': system.get('Committed_AS'),
            'system_commit_limit_bytes': system.get('CommitLimit'),
            'system_cpu_total_s': sum(cpu) / self.hz,
            'system_cpu_idle_s': idle / self.hz,
        }

    def attribution(self):
        try:
            memory = read_kib(self.proc / 'smaps_rollup')
        except (PermissionError, FileNotFoundError):
            return None
        return {
            'private_rss_bytes': memory['Private_Clean'] + memory['Private_Dirty'],
            'shared_rss_bytes': memory['Shared_Clean'] + memory['Shared_Dirty'],
            'proportional_rss_bytes': memory.get('Pss'),
        }

    def close(self):
        pass


def read_kib(path):
    values = {}
    for line in path.read_text().splitlines():
        key, _, value = line.partition(':')
        fields = value.split()
        if len(fields) == 2 and fields[1] == 'kB':
            values[key] = int(fields[0]) * 1024
    return values


class WindowsMetrics:
    def __init__(self, pid):
        from ctypes import wintypes as w

        size = ctypes.c_size_t
        self.pid = pid
        self.kernel = ctypes.WinDLL('kernel32', use_last_error=True)
        self.psapi = ctypes.WinDLL('psapi', use_last_error=True)

        class ProcessMemory(ctypes.Structure):
            _fields_ = [('cb', w.DWORD), ('faults', w.DWORD)] + [(field, size) for field in (
                'peak_rss', 'rss', 'peak_paged_pool', 'paged_pool', 'peak_nonpaged_pool',
                'nonpaged_pool', 'commit', 'peak_commit', 'private_bytes', 'private_rss',
                'shared_commit',
            )]

        class PerformanceInfo(ctypes.Structure):
            _fields_ = [('cb', w.DWORD)] + [(field, size) for field in (
                'commit_total', 'commit_limit', 'commit_peak', 'physical_total', 'physical_available',
                'system_cache', 'kernel_total', 'kernel_paged', 'kernel_nonpaged', 'page_size',
            )] + [(field, w.DWORD) for field in ('handles', 'processes', 'threads')]

        self.process_memory = ProcessMemory
        self.performance_info = PerformanceInfo
        self.filetime = w.FILETIME
        self.kernel.OpenProcess.argtypes = (w.DWORD, w.BOOL, w.DWORD)
        self.kernel.OpenProcess.restype = w.HANDLE
        self.kernel.CloseHandle.argtypes = (w.HANDLE,)
        self.kernel.CloseHandle.restype = w.BOOL
        self.kernel.GetProcessTimes.argtypes = (w.HANDLE,) + (ctypes.POINTER(w.FILETIME),) * 4
        self.kernel.GetProcessTimes.restype = w.BOOL
        self.kernel.GetSystemTimes.argtypes = (ctypes.POINTER(w.FILETIME),) * 3
        self.kernel.GetSystemTimes.restype = w.BOOL
        self.psapi.GetProcessMemoryInfo.argtypes = (w.HANDLE, ctypes.POINTER(ProcessMemory), w.DWORD)
        self.psapi.GetProcessMemoryInfo.restype = w.BOOL
        self.psapi.GetPerformanceInfo.argtypes = (ctypes.POINTER(PerformanceInfo), w.DWORD)
        self.psapi.GetPerformanceInfo.restype = w.BOOL
        self.handle = self.kernel.OpenProcess(0x0400 | 0x0010, False, pid)
        if not self.handle:
            raise ctypes.WinError(ctypes.get_last_error())

    def sample(self):
        memory = self.process_memory()
        memory.cb = ctypes.sizeof(memory)
        extended = self.psapi.GetProcessMemoryInfo(self.handle, ctypes.byref(memory), memory.cb)
        if not extended:
            memory.cb = self.process_memory.private_rss.offset
            if not self.psapi.GetProcessMemoryInfo(self.handle, ctypes.byref(memory), memory.cb):
                raise ctypes.WinError(ctypes.get_last_error())
        system = self.performance_info()
        system.cb = ctypes.sizeof(system)
        if not self.psapi.GetPerformanceInfo(ctypes.byref(system), system.cb):
            raise ctypes.WinError(ctypes.get_last_error())
        created, exited, kernel, user = [self.filetime() for _ in range(4)]
        if not self.kernel.GetProcessTimes(self.handle, *(ctypes.byref(t) for t in (created, exited, kernel, user))):
            raise ctypes.WinError(ctypes.get_last_error())
        system_idle, system_kernel, system_user = [self.filetime() for _ in range(3)]
        if not self.kernel.GetSystemTimes(*(ctypes.byref(t) for t in (system_idle, system_kernel, system_user))):
            raise ctypes.WinError(ctypes.get_last_error())

        def seconds(filetime):
            return ((filetime.dwHighDateTime << 32) + filetime.dwLowDateTime) / 10_000_000

        return {
            'user_cpu_s': seconds(user),
            'kernel_cpu_s': seconds(kernel),
            'threads': None,
            'rss_bytes': memory.rss,
            'rss_peak_bytes': memory.peak_rss,
            'private_bytes': memory.private_bytes,
            'private_rss_bytes': memory.private_rss if extended else None,
            'process_commit_bytes': memory.commit,
            'process_peak_commit_bytes': memory.peak_commit,
            'process_shared_commit_bytes': memory.shared_commit if extended else None,
            'virtual_size_bytes': None,
            'anonymous_rss_bytes': None,
            'file_rss_bytes': None,
            'shmem_rss_bytes': None,
            'system_commit_bytes': system.commit_total * system.page_size,
            'system_commit_limit_bytes': system.commit_limit * system.page_size,
            'system_cpu_total_s': seconds(system_kernel) + seconds(system_user),
            'system_cpu_idle_s': seconds(system_idle),
        }

    def attribution(self):
        return None

    def close(self):
        self.kernel.CloseHandle(self.handle)


def metrics_for(pid):
    return WindowsMetrics(pid) if os.name == 'nt' else LinuxMetrics(pid)
