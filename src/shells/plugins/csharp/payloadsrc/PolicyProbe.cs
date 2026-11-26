using System;
using System.Collections;
using System.Diagnostics;
using System.IO;
using System.Text;
using Microsoft.Win32;

/**
 * AppLocker / SRP (Software Restriction Policy) probe.
 *
 * Runs in-process inside the C# payload host (Assembly.Load, no child process),
 * so it works even when CreateProcess is blocked by policy.
 *
 * GSL5 module contract:
 *   include("PolicyProbe.Run", dll) + evalFunc("PolicyProbe.Run", "run",
 *       ReqParameter.createInvokeMethodReqParameter())   -> run(Hashtable) -> string
 *   or without invokeMethod: equals(Hashtable) + ToString() -> vars["result"]
 */
namespace PolicyProbe
{
    public class Run
    {
        private Hashtable _vars;

        public override bool Equals(object obj)
        {
            if (obj is Hashtable)
            {
                _vars = (Hashtable)obj;
                return true;
            }
            return base.Equals(obj);
        }

        public override int GetHashCode()
        {
            return base.GetHashCode();
        }

        public override string ToString()
        {
            string s = Report();
            if (_vars != null)
            {
                try { _vars["result"] = Encoding.UTF8.GetBytes(s); }
                catch (Exception) { }
            }
            return s;
        }

        public static string run(Hashtable h)
        {
            return Report();
        }

        /* ---------------- implementation ---------------- */

        private static string Report()
        {
            StringBuilder sb = new StringBuilder();
            try
            {
                Process me = Process.GetCurrentProcess();
                sb.AppendLine("[*] policy probe (in-process, no CreateProcess used for the dump)");
                sb.AppendLine("    process : " + me.ProcessName + "  pid=" + me.Id);
                sb.AppendLine("    identity: " + Environment.UserDomainName + "\\" + Environment.UserName);
                sb.AppendLine("    system  : " + Environment.OSVersion + "  clr=" + Environment.Version
                        + "  x64=" + Environment.Is64BitProcess);
                sb.AppendLine();

                DumpKey(sb, @"SOFTWARE\Policies\Microsoft\Windows\SrpV2", "AppLocker (SrpV2)");
                DumpKey(sb, @"SOFTWARE\Policies\Microsoft\Windows\Safer\CodeIdentifiers", "SRP machine (Safer)");
                DumpKey(sb, @"SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\Safer\CodeIdentifiers", "SRP current user");
                DumpKey(sb, @"SYSTEM\CurrentControlSet\Control\CI\Policy", "WDAC / CodeIntegrity");
                DumpKey(sb, @"SYSTEM\CurrentControlSet\Control\CI\Config", "WDAC config");

                sb.AppendLine("[*] candidate launch test");
                string sys = Environment.SystemDirectory;
                string win = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
                TestExe(sb, "cmd.exe", Path.Combine(sys, "cmd.exe"), "/c echo GSL-OK");
                TestExe(sb, "powershell.exe",
                        Path.Combine(win, @"System32\WindowsPowerShell\v1.0\powershell.exe"),
                        "-NoProfile -NonInteractive -Command exit");
                TestExe(sb, "certutil.exe", Path.Combine(sys, "certutil.exe"), "-?");
                TestExe(sb, "wmic.exe", Path.Combine(sys, @"wbem\wmic.exe"), "os get /value");
                TestExe(sb, "mshta.exe", Path.Combine(sys, "mshta.exe"), null);
                TestExe(sb, "rundll32.exe", Path.Combine(sys, "rundll32.exe"), null);
                TestExe(sb, "regsvr32.exe", Path.Combine(sys, "regsvr32.exe"), null);
                TestScriptHost(sb, "cscript.exe", Path.Combine(sys, "cscript.exe"));
                TestScriptHost(sb, "wscript.exe", Path.Combine(sys, "wscript.exe"));
            }
            catch (Exception ex)
            {
                sb.AppendLine("[!] " + ex.GetType().Name + ": " + ex.Message);
            }
            return sb.ToString();
        }

        private static void DumpKey(StringBuilder sb, string path, string title)
        {
            sb.AppendLine("[*] " + title + "   HKLM\\" + path);
            try
            {
                using (RegistryKey k = Registry.LocalMachine.OpenSubKey(path))
                {
                    if (k == null)
                    {
                        sb.AppendLine("    <not configured>");
                        sb.AppendLine();
                        return;
                    }
                    DumpValues(sb, k, "    ");
                    DumpSubKeys(sb, k, "    ", 0);
                }
            }
            catch (Exception ex)
            {
                sb.AppendLine("    read error: " + ex.Message);
            }
            sb.AppendLine();
        }

        private static void DumpSubKeys(StringBuilder sb, RegistryKey k, string indent, int depth)
        {
            if (depth >= 3)
            {
                return;
            }
            string[] names = k.GetSubKeyNames();
            for (int i = 0; i < names.Length; i++)
            {
                try
                {
                    using (RegistryKey sub = k.OpenSubKey(names[i]))
                    {
                        if (sub == null) continue;
                        sb.AppendLine(indent + "[" + names[i] + "]");
                        DumpValues(sb, sub, indent + "  ");
                        DumpSubKeys(sb, sub, indent + "  ", depth + 1);
                    }
                }
                catch (Exception ex)
                {
                    sb.AppendLine(indent + "[" + names[i] + "] error: " + ex.Message);
                }
            }
        }

        private static void DumpValues(StringBuilder sb, RegistryKey k, string indent)
        {
            string[] names = k.GetValueNames();
            for (int i = 0; i < names.Length; i++)
            {
                string v;
                try
                {
                    object o = k.GetValue(names[i]);
                    v = Format(o);
                }
                catch (Exception ex)
                {
                    v = "<error: " + ex.Message + ">";
                }
                sb.AppendLine(indent + (names[i].Length == 0 ? "(default)" : names[i]) + " = " + v);
            }
        }

        private static string Format(object o)
        {
            if (o == null)
            {
                return "<null>";
            }
            byte[] b = o as byte[];
            if (b != null)
            {
                StringBuilder sb = new StringBuilder("0x");
                int n = Math.Min(b.Length, 32);
                for (int i = 0; i < n; i++)
                {
                    sb.Append(b[i].ToString("X2"));
                }
                if (b.Length > n) sb.Append("...");
                return sb.ToString();
            }
            return o.ToString();
        }

        private static void TestExe(StringBuilder sb, string name, string path, string args)
        {
            if (!File.Exists(path))
            {
                sb.AppendLine("    " + name + " : not found (" + path + ")");
                return;
            }
            if (args == null)
            {
                sb.AppendLine("    " + name + " : present (not launched)");
                return;
            }
            Launch(sb, name, path, args, 4000);
        }

        private static void TestScriptHost(StringBuilder sb, string name, string path)
        {
            if (!File.Exists(path))
            {
                sb.AppendLine("    " + name + " : not found (" + path + ")");
                return;
            }
            string vbs = Path.Combine(Path.GetTempPath(), "pp_" + Guid.NewGuid().ToString("N") + ".vbs");
            try
            {
                File.WriteAllText(vbs, "WScript.Quit 0\r\n");
                Launch(sb, name, path, "//nologo \"" + vbs + "\"", 4000);
            }
            catch (Exception ex)
            {
                sb.AppendLine("    " + name + " : setup error " + ex.Message);
            }
            finally
            {
                try { File.Delete(vbs); } catch (Exception) { }
            }
        }

        private static void Launch(StringBuilder sb, string name, string path, string args, int timeoutMs)
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo(path, args);
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                Process p = Process.Start(psi);
                bool done = p.WaitForExit(timeoutMs);
                int code = 0;
                if (done)
                {
                    code = p.ExitCode;
                }
                else
                {
                    try { p.Kill(); } catch (Exception) { }
                }
                p.Close();
                sb.AppendLine("    " + name + " : LAUNCH OK  exit=" + (done ? code.ToString() : "timeout"));
            }
            catch (Exception ex)
            {
                string msg = ex.Message;
                Exception inner = ex.InnerException;
                if (inner != null) msg += " | inner=" + inner.Message;
                sb.AppendLine("    " + name + " : BLOCKED  " + ex.GetType().Name + ": " + msg);
            }
        }
    }
}
