#include <windows.h>

int main(void) {
    SYSTEM_INFO info;
    MEMORYSTATUSEX memory;
    DWORD written = 0;
    static const char pass[] = "DESKBOXNT_PHASE3_ARM64_OK\r\n";
    static const char fail[] = "DESKBOXNT_PHASE3_ARM64_FAIL\r\n";

    GetNativeSystemInfo(&info);
    memory.dwLength = sizeof(memory);
    const BOOL memory_ok = GlobalMemoryStatusEx(&memory);
    const BOOL arm64 = info.wProcessorArchitecture == PROCESSOR_ARCHITECTURE_ARM64;
    const BOOL passed = arm64 && memory_ok && memory.ullTotalPhys > 0;
    const char *text = passed ? pass : fail;
    const DWORD length = passed ? sizeof(pass) - 1 : sizeof(fail) - 1;

    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), text, length, &written, 0);
    return passed && written == length ? 0 : 3;
}
