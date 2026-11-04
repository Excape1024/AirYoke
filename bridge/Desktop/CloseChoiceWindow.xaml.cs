using System.Windows;
namespace AirYoke.Bridge.Desktop;
public partial class CloseChoiceWindow : Window
{
    public CloseAction Choice { get; private set; }
    public bool RememberChoice => Remember.IsChecked == true;
    public CloseChoiceWindow() { InitializeComponent(); }
    private void ExitClick(object sender, RoutedEventArgs e) { Choice = CloseAction.Exit; DialogResult = true; }
    private void TrayClick(object sender, RoutedEventArgs e) { Choice = CloseAction.Tray; DialogResult = true; }
}
