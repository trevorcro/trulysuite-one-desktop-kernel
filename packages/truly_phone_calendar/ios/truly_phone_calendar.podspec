#
# truly_phone_calendar's iPhone side through CocoaPods, for a build with Swift
# Package Manager off (truly_phone_calendar/Package.swift is the same code).
#
Pod::Spec.new do |s|
  s.name             = 'truly_phone_calendar'
  s.version          = '0.1.0'
  s.summary          = "The phone's calendar, read on the phone only."
  s.homepage         = 'https://trulysuite.com'
  s.license          = { :type => 'Proprietary' }
  s.author           = { 'Truly Suite' => 'trulysuite.com' }
  s.source           = { :path => '.' }
  s.source_files     = 'truly_phone_calendar/Sources/truly_phone_calendar/**/*.swift'
  s.dependency 'Flutter'
  s.platform         = :ios, '13.0'
  s.frameworks       = 'EventKit'
  s.pod_target_xcconfig = { 'DEFINES_MODULE' => 'YES' }
  s.swift_version    = '5.0'
end
