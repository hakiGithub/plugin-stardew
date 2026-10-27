// 桩程序集：只声明编译期需要的类型与成员，不含任何逻辑。
//
// 用途：在没有星露谷游戏本体的机器上验证 bridge mod 的 C# 代码能否编译。
//
// 重要限制：桩只能证明「代码语法与类型引用形式自洽」，
// 不能证明「这些 API 在真实 SMAPI/游戏里确实存在且签名如此」。
// 真实 API 校验必须在装有游戏的机器上做（见 bridge/README.md 待实测项）。

using System;
using System.Collections;
using System.Collections.Generic;
using StardewModdingAPI.Events;

namespace StardewModdingAPI
{
    public interface IModHelper
    {
        IReflectionHelper Reflection { get; }
        IMonitor Monitor { get; }
        IModEvents Events { get; }
        IManifest ModManifest { get; }
        string DirectoryPath { get; }
    }

    public interface IReflectionHelper
    {
        IReflectedField<T> GetField<T>(Type type, string name);
        IReflectedField<T> GetField<T>(object obj, string name);
        IReflectedMethod GetMethod(Type type, string name);
        IReflectedProperty GetProperty(Type type, string name);
    }

    public interface IReflectedField<T>
    {
        T GetValue();
        void SetValue(T value);
    }

    public interface IReflectedMethod
    {
        object Invoke(params object[] args);
    }

    public interface IReflectedProperty
    {
        object GetValue();
    }

    public interface IMonitor
    {
        void Log(string message, LogLevel level = LogLevel.Trace);
        void Verbose(string message);
        void Debug(string message);
        void Warn(string message);
        void Error(string message);
    }

    public enum LogLevel
    {
        Trace,
        Debug,
        Info,
        Warn,
        Alert,
        Error
    }

    public interface IModEvents
    {
        IGameLoopEvents GameLoop { get; }
        ISpecializedEvents Specialized { get; }
    }

    public interface IGameLoopEvents
    {
        event EventHandler<UpdateTickedEventArgs> UpdateTicked;
        event EventHandler<SaveLoadedEventArgs> SaveLoaded;
        event EventHandler<ReturningToTitleEventArgs> ReturningToTitle;
        event EventHandler<GameLaunchedEventArgs> GameLaunched;
    }

    public interface ISpecializedEvents
    {
        event EventHandler<GameLaunchedEventArgs> GameLaunched;
    }

    public abstract class Mod : IDisposable
    {
        protected IModHelper Helper { get; } = null!;
        protected IMonitor Monitor { get; } = null!;
        protected IManifest ModManifest { get; } = null!;
        public abstract void Entry(IModHelper helper);

        /// <summary>SMAPI 在卸载模组时调用；子类覆写以释放资源。</summary>
        protected virtual void Dispose(bool disposing)
        {
        }

        public void Dispose()
        {
            Dispose(true);
        }
    }

    public interface IMod
    {
        void Entry(IModHelper helper);
    }

    public interface IManifest
    {
        string UniqueID { get; }
        string Name { get; }
        string Version { get; }
    }
}

namespace StardewModdingAPI.Events
{
    public class UpdateTickedEventArgs : EventArgs
    {
    }

    public class GameLaunchedEventArgs : EventArgs
    {
    }

    public class SaveLoadedEventArgs : EventArgs
    {
    }

    public class ReturningToTitleEventArgs : EventArgs
    {
    }
}

namespace StardewValley
{
    /// <summary>游戏里的可同步字符串（.Value 取真值）。</summary>
    public class NetString
    {
        public string Value { get; set; } = "";
    }

    public class Game1
    {
        public static int gameMode;
        public static bool IsMasterGame;
        public static Farmer player;
        public static Server server;
        public static Dictionary<string, string> bannedUsers;
        public static Event CurrentEvent;
        public static string whereIsTodaysFest;
        public static Multiplayer multiplayer;

        /// <summary>公开访问器（上游另有一个受保护的同名字段）。</summary>
        public static Multiplayer Multiplayer { get; }

        // 世界状态
        public static string currentSeason;
        public static int dayOfMonth;
        public static int year;
        public static int timeOfDay;
        public static GameLocation currentLocation;
        public static bool IsPaused;

        // 玩家集合
        public static IEnumerable<Farmer> getAllFarmers() => null!;
        public static IEnumerable<Farmer> getOnlineFarmers() => null!;
        public static IEnumerable<Farmer> getAllFarmersIncludingDisconnected() => null!;
    }

    public class GameLocation
    {
        public string Name;
        public string NameOrUniqueName;
    }

    public class Farmer
    {
        public long UniqueMultiplayerID;
        public string Name;
        public string displayName;
        public GameLocation currentLocation;
        public bool IsMainPlayer;
        public bool isActive() => true;
        public NetString farmName;
    }

    public class Event
    {
        public bool isFestival;
        public string id;
        public bool isFestivalMainEvent;
        public void answerDialogueQuestion(NPC who, string answer) { }
    }

    public class NPC
    {
        public string Name;
        public string displayName;
    }

    public class Multiplayer
    {
        public Farmer getFarmer(long id) => null!;
        public void saveFarmhands() { }
        public void kick(long id) { }
        public void ban(long id) { }
        public void sendChatMessage(string message) { }
        public bool isDisconnecting(Farmer f) => false;
    }

    public class SaveGame
    {
        public IEnumerator<int> getSaveEnumerator() => null!;
    }

    public class Server
    {
        public void kick(long id) { }
        public void ban(long id) { }
    }

    public class Constants
    {
        public static string GamePath;
        public static string SavesPath;
        public static string SaveFolderName;
        public static string CurrentSavePath;
    }
}

namespace xTile
{
    public class Dummy
    {
    }
}

namespace Microsoft.Xna.Framework
{
    public struct Rectangle
    {
        public int X;
        public int Y;
        public int Width;
        public int Height;
    }
}




