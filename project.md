<!-- Assignment 3 brief, demo requirements and marking rubric. -->

# Assignment 3 : Java Application and Demo

## Description

Congratulations, you have made it through to the final assessment item for COMP3011 Cloud and Concurrent Programming. In this final assignment, you will enhance your video player from Assignment 2 to display subtitles during playback.

Subtitles are a common requirement in both live video broadcasts and media streaming services. They display legible text that matches the words spoken in the dialogue near the bottom of the screen timed to appear when the words are spoken. They allow people to keep up with character dialogue or other spoken words in noisy enviroments or simply to allow people to follow spoken dialogue with the sound muted. In the absence of studio provided captions, dynamic subtitles also allow people who are deaf to follow dialogue and sometimes can assist non-native speakers to better follow too.

Your design and construction of this application is expected to draw heavily from Assignment 1 and Assignment 2, allowing you to reuse code and techniques you have already put into working software. Indeed, it is recommended that you begin Assignment 3 with your best working multi-threaded video player from Assignment 2 and your speech-to-text web server from Assignment 1 as starting points. (If you have no working code for Assignment 1 or 2, see Other Information and Resources below.)

The end of Assignment 3 is a viva, giving you the opportunity to present your running software to show what you have achieved and to talk about some design and technical aspects of your implementation. The viva is much like presenting in a professional setting at the end of a product release for an internal company presentation and is a great opportunity to develop presentation and technical communication skills.

## Aim

This assignment asks you to produce a complete end user application that relies on cloud and concurrent programming to meet its functionality and performance objectives. The application is a non-trivial piece of software with some open ended design and completion requirements — see Specifications below — so the assignment not only gives you the opportunity to apply and demonstrate what you have learnt in cloud and concurrent programming, but also apply engineering judgement to your design choices based on the time available. Finally, a viva allows you to communicate what you have achieved and how you have achieved it.

These aims:

- Let you prove that you are the designer and developer of a user level application that applies principles of cloud and concurrent computing for its successful operation.
- Expose you to a professional simulation, where you are required to produce, prepare and demonstrate working software by a deadline, as would be the expectation with professional work.
- Promote key graduate qualities including:
  - Being able to apply a broad body of knowledge underpinned by a strong foundation in Computer Science and Information Technology.
  - Analysis and problem solving ability through applying critical thinking skills to the design and development of software solutions.
  - Skills in presenting outcomes and arguments using demonstration and verbal communication.

You must be able to explain your code and reason about suggested changes to it in the viva. This does not mean you have to know every single line, but you need to be able to demonstrate that you have seen and thought about what is there, rather than demonstrating something that is not a product of your own thinking and effort. It does not have to be perfect according to the specification to get a high mark.

| Due date: | Viva week: | Weighting: |
| --- | --- | --- |
| Thursday, November 19 (11:59pm) | starts Monday, November 23 | 50% |

## Course Learning Outcomes

This assignment will help you work towards all of the course learning outcomes:

- CLO1: Implement threading and synchronisation correctly in a high-level language supporting concurrency.
- CLO2: Construct safe high performance parallel and concurrent software using sound theoretical techniques.
- CLO3: Design and build cloud-based applications that provide web-based services and utilise other web-based APIs in their implementation.
- CLO4: Build complex applications that safely integrate concurrency with web services to create high performance solutions that are resistant to deadlocks and timeouts.
- CLO5: Design and build privacy and security compliant applications that utilise web-based APIs.

## End User Software Requirements

### Assignment 2 recap

Assignment 2 required taking a basic starting video player and allowing layered effects to be added via the addition of frame processors specified on the command line. Additionally, multi-threading was required to enhance the performance of the video player, measured by how many effects could be run simultaneously whilst retaining smooth playback. Multi-threading had to be introduced without any changes to the basic player's look or other functions.

**Assignment 3 requires the addition of a new function and a change to the look:**

1. A single additional command line option to specify a new frame processor, able to be applied and used like the others:

   ```text
   -S, --subtitle-frames  Add speech-to-text subtitles to frames
   ```

2. A single additional button to be added immediately to the right of the mute button to toggle subtitles on and off. This button should be the same size and shape as the other buttons and use suitable icons to indicate role and state. It should begin enabled if `--subtitle-frames` has been specified on the command line and disabled if not, but, either way, should be togglable during playback to control the appearance/disappearance of subtitle text.
3. The action of pressing the button must also be available through pressing the 's' key.
4. When enabled, there should be realtime rendering of subtitle text onto the playing video, conforming to the following guidelines\* whenever practical:
   1. The subtitle text should be legible regardless of the frame background.
   2. Subtitle text should be rendered using a san serif white font with a black outline.
   3. Subtitle text should be legible regardless of the frame background and disrupt the playing video scene as little as possible.
   4. Subtitle text should not exceed 42 characters per line.
   5. Subtitle text should not exceed two lines. Prefer one line when possible.
   6. Subtitle text for an entire phrase or sentence should appear on screen at the moment it is spoken, remaining there for no less than 1 second and no more than 7 seconds
   7. Subtitle text should be synchronised with dialogue at phrase and sentence level where possible - ie. bring up new subtitles following natural pauses in the dialogue where the timing permits.
   8. Line breaks, if required, should occur after punctuation where possible.
5. Subtitles should be removed as soon as subtitles are toggled off and be displayed as soon as practical after being toggled on.
6. Toggling subtitles on and off should not affect playback continuity of the video or audio in any way.

\* See Sources below for a more complete version of these guidelines required for offline subtitles in production studios.

## Other Requirements

### Required Cloud API and Implementation Information for Subtitle Text

1. Subtitle text must be retrieved from a cloud API you provide at `http://localhost:8080/api/v1/subtitles` .
2. This end point must receive original media audio sent from your video player and return text and timing information suitable for your video player to display subtitles.
3. Your web server must use `https://api.openai.com/v1/audio/transcriptions` to obtain subtitle text using the `whisper-1` model and the `verbose_json` response format with both `timestamp_granularities[]=word` and `timestamp_granularities[]=segment` requested.
   1. Sub-titles are not expected to be displayed for segments returning `noSpeechProb > 0.6` and `aveLogProb < -1.0`, otherwise they are.
4. Cumulative total usage information from the transcription service must be tracked and reported in seconds via `http://localhost:8080/api/v1/global/usage` . A GET request on this end point is expected to return a single JSON structure { "usage": s } where s is a floating point number.
5. You may cache transcription data on your web server to prevent repeat media plays across multiple clients reusing the `whisper-1` model to obtain both cost savings and timeliness gains when generating subtitles.

## Advice for Assignment 3 Coding

Assignment 3 is deliberately lighter on strict specifications and starter code than Assignment 1 and 2. It is presented to you more as a real world problem with requirements coming from an end user ("I want subtitles!") and only *some* degree of technical specification of the Cloud APIs needed for implementation. But you will soon discover that much is left *unspecified*, and you are expected and required to make engineering decisions here based on your judgement as to what is best. Often there is no one right answer, just decisions to be made and sometimes trade-offs between doing things a certain way versus doing things another way (e.g. simpler to implement, but not quite as good an end result). Don't be afraid to make a call on something and choose to do it that way. This is exactly the kind of skill we want to see in your implementations and to bring out with some discussion in the Viva (see below).

Because working software is require to be demonstrated at the end of this assignment, it is strongly advised that you do some design thinking and time management planning up front to break the problem up into independent smaller problems that you can tackle as separate sub-tasks. Make sure your architecture allows them to be implemented independently from each other.

In case you don't get everything done, you still need working software, so plan for this!

Some subtasks to consider:

1. Obtaining the content and timing of the words that need displaying.
2. The realtime rendering of letters and punctuation onto video frames.
3. The dynamic coordination of the above under:
   - Normal playback.
   - Resumption after seeking.
4. GUI appearance changes: button addition and hotkey wiring.
5. Resilience against speech-to-text service availability, changes in latency, losing access to media file etc.
6. Optional addition of server-side caching.
   - Handling transitions from cache hits to cache misses.
   - Building a cache design that performs under arbitrary seeking and resumptions.

You do not need to solve all of these to a professional standard to pass, but you do need to be able to show what you have done.

Begin by think of cheap, quick ways of stubbing out a few of these subtasks to get going.

For example:

- Implement 1 with a stub inside the video player client that returns text and timings for a known video (or even just garbage words to start with).
- Use the console for 2 until you have time to research and looking into rendering and writing a new frame processor. (Remember you have lots of rendering code on hand in the existing frame processors and also can use LLMs to learn about various approaches to text rendering in JavaFX very quickly.)
- Do not waste time on 4 making it look beautiful — piggy back off the existing code to get something up and going early, then refine it later if you have time.
- Think about 6, but it is optional, so do not start on a cache implementation in your web server until you are happy with other aspects of your Assignment 3 video player.

## Advice for Assignment 3 Viva

- The Assignment 3 Viva is your opportunity to show what you have achieved with Assignment 3.
- We want you to bring your laptop or use a provided machine to demonstrate your running video player, so come prepared:
  - If you are using your own device, do not forget the power adaptor!
  - Make sure your video player is ready to run, there is no time for configuration or debugging.
  - Have an idea of what you want to show and how you want to demonstrate the functionality, especially showing subtitles, turning subtitles on and off, seeking forward and backwards during the playback and anything else you think is relevant to the end user.
- You will be required to illustrate what happens when your video player:
  - Plays a movie you have not seen before from a USB flash drive.
  - Loses then re-establishes network connectivity with subtitles on.
  - Loses access to its media file (ie. USB flash drive is removed during playback).

  ... so come prepared for these scenarios.

- If you do not have a valid API key for your web server to reach `https://api.openai.com/v1/audio/transcriptions` one will be provided in a file named *key.txt* on the USB flash drive.
- Following demonstration, the marker will ask you one or two questions *about your video player* which will likely involve bringing up some source code and talking about it. You do not need to memorise a whole lot of material from the course for this or know every line of your code backwards. You just need to explain where you implemented some things and why you chose certains ways to do it. This is not to examine you on the best technique but to prove that your own thinking has gone into the solution — that is all that is required here.
- The entire Viva is expected to take no more than 15 minutes and possibly less if everything in your demonstration goes smoothly.

## Other Information and Resources

### Starter Code for Assignment 3

If you have no working code from Assignment 1 or Assignment 2, you are free to download the **zip here** for for:

A. An implementation of a Spring Boot speech to text web site from Assignment 1 which can serve as a useful starting point for the https://localhost:8080 web server for this assignment.

B. The single threaded video player starter code provided for Assignment 2 but with Part 1 done, which means the command line parsing and controller initialisation logic has been added but not any threading. This can serve as a useful starting point for the desktop application component for this assignment.

It is recommended that you work with and extend your existing code from the earlier assignments.

### TITAN Testing

TITAN is available for Assignment 3 and is there to test basic functions only. The rest is up to you to show us in the Viva.

A free API key for reaching `https://api.openai.com/v1/audio/transcriptions` from your web server *when testing locally* is available for download on TITAN. Go to the Assignment 3 Community board and download the Test Data zip containing *key.txt* if you want to get the key.

> Community　 My Dashboard
>
> Current Tenant
>
> Class Progress　 Assignment 3　 Test Data　 Live updates active

> Please do not divulge the key to anyone else, copy it on to any communication media, or use it for purposes other than local testing for this assignment. To minimise risk of leakage/abuse, the key will be invalidated and replaced frequently so if a previous key download no longer has permission to access the openai endpoint, try a fresh key download before anything else.

### Sources

1. Guidelines on subtitle appearance and dynamics are a simplified derivation of information provided in:
   1. https://dcmp.org/learn/captioningkey
   2. https://partnerhelp.netflixstudios.com/hc/en-us/articles/215758617-Timed-Text-Style-Guide-General-Requirements
   3. https://partnerhelp.netflixstudios.com/hc/en-us/articles/217350977-English-USA-Timed-Text-Style-Guide

   (for general interest only — reading these is not required)

## View Rubric

### Assignment 3

#### Video Player Functionality

**Criterion long description**

Assesses the functionality user experience of the video player, focussing on using the new subtitle functionality.

| Ratings | Criteria | Points |
| --- | --- | --- |
| **High Distinction** | The video player demonstrates full functionality with both demonstration and unseen media, providing an excellent subtitle experience that improves with caching on the second viewing, especially after seeking forward. All functions from Assignment 2 are preserved. The player handles the intermingling of Assignment 2 effects with subtitles, even under high effects load (e.g. all effects applied simultaneously). | 25 to >21.24 pts |
| **Distinction** | The video player demonstrates full functionality with both demonstration and unseen media, providing a good subtitle experience that can be suppressed and resumed, and continued after seeking. All functions from Assignment 2 are preserved. The player handles the intermingling of Assignment 2 effects with subtitles. | 21.24 to >18.74 pts |
| **Credit** | The video player continues to function well on an unseen media example, and only lacks minor functional completeness polish: either does not display subtitles completely according to specifications, or has lost some minor functionality from Assignment 2. | 18.74 to >16.24 pts |
| **Pass** | The video player correctly plays the demonstration media and preserves all functionality from Assignment 2, either:<br>- successfully demonstrating some ability to display subtitles, but lacks full functionality for enabling or disabling subtitles, or lacks full functionality for the display of subtitles in the video frame window, or,<br>- the video player demonstrates subtitle functionality but has lost functionality from Assignment 2 starter code, such as the ability to playback smoothly, pause, seek or rewind and combine subtitles with applied effects. | 16.24 to >12.49 pts |
| **Fail** | The video player fails to play any media or does not show any functional increment from the Assignment 2 starter code. | 12.49 to >0 pts |

**Points: /25 pts**

#### Video Player Performance and Stability

**Criterion long description**

Assesses the performance and stability user experience of your video player, in particular when using the new subtitle functionality.

| Ratings | Criteria | Points |
| --- | --- | --- |
| **High Distinction** | The video player is flawless during testing/demonstration. It recovers from network outage (subtitles are expected to continue during network outage if they have been seen before in another session due to web server caching). The player gracefully handles loss of media stream by not crashing. | 25 to >21.24 pts |
| **Distinction** | The video player is flawless during testing/demonstration. It recovers from network outage (subtitles are not expected to continue during network outage but are expected to resume after restoration). The player gracefully handles loss of media stream by not crashing. | 21.24 to >18.74 pts |
| **Credit** | The video player handles loss of network connectivity and loss of media by not crashing, but either does not recover well - e.g. locks up or needs unneeded extra steps from the user to recover. All other stability aspects perform well. | 18.74 to >16.25 pts |
| **Pass** | The video player is stable and sound under normal operations but still may experience some crashes on loss of media or under heavy testing. | 16.25 to >12.49 pts |
| **Fail** | The video player crashes on basic operations (seeking, pause, rewind, toggle of sound, toggle of subtitles, window resizing etc.) or on loss of network connectivity. | 12.49 to >0 pts |

**Points: /25 pts**

#### Architecture and Code

**Criterion long description**

Assesses your video player and web server code for clear and effective use of cloud and concurrent programming techniques to launch and coordinate threads, protect shared state, and avoid lockups and resource starvation. Your code will also be assessed for understandability and maintainability by examining appropriate application of comments, authorship and attribution.

| Ratings | Criteria | Points |
| --- | --- | --- |
| **High Distinction** | The code is clearly written to meet the specification and is modular and easy to follow. It contains suitable attribution and accreditation and has clearly been written with sustainability/maintainabil in mind with excellent naming, architecture and security practices (no API keys leaked in code or comments). | 25 to >18.74 pts |
| **Distinction** | The code is written to meet the specification and contains suitable attribution and accreditation and has clearly been written with sustainability/maintainabil in mind with good naming, a clear architecture, and good security practices (no API keys leaked in code or comments). | 18.74 to >16.24 pts |
| **Credit** | The code is written to meet the specification and contains suitable attribution and accreditation, but contains sustainability/maintainabil shortcomings, such as poor naming, poor separation of concerns or poor security practices (API keys leaked in code or comments). | 16.24 to >12.49 pts |
| **Pass** | There is clear intent in the code to introduce subtitle functionality but adherence to the specification is lacking in multiple areas, or there is little evidence of architectural thought or ownership introducing the subtitle functionality. | 12.49 to >0 pts |
| **Fail** | The code shows no coherent attempt to introduce subtitle functionality. | 0 pts |

**Points: /25 pts**

#### Viva Preparation and Performance

**Criterion long description**

Assess your ability to prepare for and conduct a software demonstration of a complex application that safely integrates concurrency with web services to create a high performance solution that is resistant to deadlocks and timeouts.

| Ratings | Criteria | Points |
| --- | --- | --- |
| **High Distinction** | You have clearly come prepared for all aspects of the viva, including setting up and running your software with demonstration media ready, multiple effects ready but with a clear focus on the new Assignment 3 functionality. Playing an unseen media file of a USB drive is smooth. There is evidence of anticipation of responses and questions because you are ready to show things when asked. Your video player demonstration is complete and smooth from start to finish, clearly and confidently showing what works and what does not work in your final player. You actively listen to your audience and promote interest and enthusiasm in your work through your demonstration. Your treatment of provided API keys is secure. | 25 to >18.74 pts |
| **Distinction** | Your video player demonstration is complete and smooth from start to finish, clearly showing what works and what does not work in your final player. Playing an unseen media file of a USB drive is smooth. Your demonstration could be improved by engaging the audience with better active listening, or promoting interest and enthusiasm in your work. | 18.74 to >16.24 pts |
| **Credit** | Your video player demonstration is complete, disclosing what works and what doesn't work in an informed manner. You are able to demonstrate playing unseen media off a USB drive but other aspects of your demonstration lack polish or attention to detail that could have been avoided with better preparation. | 16.24 to >12.49 pts |
| **Pass** | An attempt was made at demonstrating the video player in the viva, but your presentation has technical problems that should have been avoided with more preparation. For example, technical problems or a lot of hassle using the provided API key or playing an unseen media file off a USB drive. | 12.49 to >0 pts |
| **Fail** | You show little or no preparation for the Viva, either: computer not ready, no power adaptor, software not ready to run, no interest in the Viva, nothing engaging about the presentation. | 0 pts |

**Points: /25 pts**
