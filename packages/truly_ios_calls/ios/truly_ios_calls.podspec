# truly_ios_calls on the iPhone through CocoaPods, for a build with Swift
# Package Manager off (Package.swift is the same code).
Pod::Spec.new do |s|
  s.name             = 'truly_ios_calls'
  s.version          = '0.1.0'
  s.summary          = 'Truly calls on the iPhone\'s own call screen.'
  s.homepage         = 'https://trulysuite.com'
  s.license          = { :type => 'Proprietary' }
  s.author           = { 'Truly Suite' => 'trulysuite.com' }
  s.source           = { :path => '.' }
  s.source_files     = 'truly_ios_calls/Sources/truly_ios_calls/**/*.swift'
  s.resource_bundles = { 'truly_ios_calls_privacy' => ['truly_ios_calls/Sources/truly_ios_calls/PrivacyInfo.xcprivacy'] }
  s.dependency 'Flutter'
  s.frameworks       = 'AVFoundation', 'CallKit', 'Contacts', 'PushKit', 'Security', 'UIKit'
  s.platform         = :ios, '15.0'
  s.swift_version    = '5.0'
end
