"""Windows-only launcher. Limit commit and affinity before the first host instruction."""
import os
from pathlib import Path
import subprocess
import win32api,win32con,win32job,win32process,win32event
import msvcrt
import psutil


class LimitedHost:
    def __init__(self, argv, *, cwd, env, stdout, stderr, memory, cores):
        allowed = psutil.Process().cpu_affinity()
        if not 1 <= cores <= len(allowed) or not 128 <= memory <= 4096:
            raise ValueError('Invalid resource limits')
        self.job = win32job.CreateJobObject(None, '')
        cls = win32job.JobObjectExtendedLimitInformation
        info = win32job.QueryInformationJobObject(self.job, cls)
        basic = info['BasicLimitInformation']
        basic['LimitFlags'] = (win32job.JOB_OBJECT_LIMIT_JOB_MEMORY |
                               win32job.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE |
                               win32job.JOB_OBJECT_LIMIT_AFFINITY)
        basic['Affinity'] = sum(1 << n for n in allowed[:cores])
        info['JobMemoryLimit'] = memory << 20
        win32job.SetInformationJobObject(self.job, cls, info)
        checked = win32job.QueryInformationJobObject(self.job, cls)
        if (checked['JobMemoryLimit'] != memory << 20 or
                checked['BasicLimitInformation']['Affinity'] != basic['Affinity']):
            raise RuntimeError('Cannot verify job limits')
        si = win32process.STARTUPINFO()
        si.dwFlags = win32con.STARTF_USESTDHANDLES
        with open(os.devnull, 'rb') as null:
            si.hStdInput = msvcrt.get_osfhandle(null.fileno())
            si.hStdError = si.hStdOutput = msvcrt.get_osfhandle(stdout.fileno())
            for h in (si.hStdInput, si.hStdOutput):
                os.set_handle_inheritable(int(h), True)
            try:
                self.handle, thread, self.pid, _ = win32process.CreateProcess(
                    argv[0], subprocess.list2cmdline(argv), None, None, True,
                    win32con.CREATE_SUSPENDED | win32con.CREATE_NO_WINDOW, env, str(cwd), si)
            finally:
                os.set_handle_inheritable(int(si.hStdOutput), False)
        self.returncode = None
        try:
            win32job.AssignProcessToJobObject(self.job, self.handle)
            actual = psutil.Process(self.pid).cpu_affinity()
            if set(actual) != set(allowed[:cores]):
                raise RuntimeError(f'Affinity not enforced: {actual}')
            print(f'[limit] JobMemoryLimit={memory} MiB affinity={actual}', flush=True)
            win32process.ResumeThread(thread)
        except BaseException:
            win32api.TerminateProcess(self.handle, 1)
            raise
        finally:
            thread.Close()

    def __enter__(self):
        return self

    def poll(self):
        if win32event.WaitForSingleObject(self.handle, 0) == win32event.WAIT_OBJECT_0:
            self.returncode = win32process.GetExitCodeProcess(self.handle)
        return self.returncode

    def wait(self, timeout=None):
        delay = win32event.INFINITE if timeout is None else int(1000*timeout)
        if win32event.WaitForSingleObject(self.handle, delay) == win32event.WAIT_TIMEOUT:
            raise subprocess.TimeoutExpired('limited host', timeout)
        return self.poll()

    def kill(self):
        win32job.TerminateJobObject(self.job, 1)

    def __exit__(self, *_):
        if self.poll() is None:
            self.kill()
            self.wait()
        self.peak = win32job.QueryInformationJobObject(
            self.job, win32job.JobObjectExtendedLimitInformation)['PeakJobMemoryUsed']
        self.handle.Close()
        self.job.Close()
