using System.IO;
using System.Text.Json;

namespace AirYoke.Bridge.Desktop;

public enum CloseAction { Ask, Exit, Tray }
public sealed class DesktopSettings
{
    public CloseAction CloseAction { get; set; } = CloseAction.Ask;
    public bool TrayHintShown { get; set; }
    public bool BluetoothEnabled { get; set; } = true;
    public bool WiredEnabled { get; set; } = true;
    public static string FilePath => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "AirYoke", "desktop-v2.json");
    public static DesktopSettings Load()
    {
        if (!File.Exists(FilePath)) return new();
        var settings = JsonSerializer.Deserialize<DesktopSettings>(File.ReadAllText(FilePath)) ?? throw new InvalidDataException("设置文件为空");
        if (!Enum.IsDefined(settings.CloseAction)) settings.CloseAction = CloseAction.Ask;
        return settings;
    }
    public void Save()
    {
        Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
        string temp = FilePath + ".tmp";
        File.WriteAllText(temp, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
        File.Move(temp, FilePath, true);
    }
}
